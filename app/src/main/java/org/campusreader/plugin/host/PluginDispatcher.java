package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.plugin.BuiltinPlugin;
import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.PluginContract;
import org.campusreader.plugin.PluginContext;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Single-threaded event dispatcher per profile (BCPP §4: ordered delivery per source identity,
 * at-least-once semantics with ledger-backed dedupe, cooperative handler timeout). Plugin
 * enablement is consulted before the dedupe claim so that a disabled plugin leaves no claim
 * behind and receives the event again once re-enabled.
 */
final class PluginDispatcher {
    static final long HANDLER_TIMEOUT_MS = 5000;
    private static final int RESULTS_KEEP_PER_PLUGIN = 2000;
    private static final long RESULTS_RETENTION_MS = 90L * 24 * 60 * 60 * 1000;

    private final ExecutorService bus;
    private final ExecutorService handlers;
    private volatile List<BuiltinPlugin> plugins;
    private final PluginPrefs prefs;
    private final CampusNoticeStore store;
    private final StoreNotices notices;
    private final StoreEventDedupeLedger ledger;
    private final StorePatchSink results;

    PluginDispatcher(CampusNoticeStore store, List<BuiltinPlugin> plugins, PluginPrefs prefs) {
        this.store = store;
        this.bus = Executors.newSingleThreadExecutor(daemonFactory("plugin-bus"));
        this.handlers = Executors.newCachedThreadPool(daemonFactory("plugin-handler"));
        this.plugins = plugins;
        this.prefs = prefs;
        this.notices = new StoreNotices(store);
        this.ledger = new StoreEventDedupeLedger(store);
        this.results = new StorePatchSink(store, notices, "platform");
    }

    /** Builds the per-plugin context; each plugin gets its own patch sink for attribution. */
    PluginContext contextFor(String pluginId) {
        return new PluginContextImpl(pluginId, store, notices, new StorePatchSink(store, notices, pluginId), ledger, this);
    }

    private static ThreadFactory daemonFactory(final String prefix) {
        return new ThreadFactory() {
            private final AtomicInteger index = new AtomicInteger();
            @Override public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, prefix + "-" + index.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        };
    }

    /** Replaces the plugin list (install/uninstall/enable change); unloads removed plugins. */
    void setPlugins(List<BuiltinPlugin> next) {
        List<BuiltinPlugin> previous = this.plugins;
        this.plugins = next;
        if (previous == null) return;
        for (BuiltinPlugin old : previous) {
            boolean stillPresent = false;
            for (BuiltinPlugin candidate : next) {
                if (candidate.id().equals(old.id())) { stillPresent = true; break; }
            }
            if (!stillPresent) {
                try { old.onUnload(); } catch (RuntimeException ignored) { /* best effort */ }
            }
        }
    }

    /** Async entry point used by the platform. */
    void enqueue(final EventEnvelope envelope) {
        bus.execute(new Runnable() { @Override public void run() { deliver(envelope); } });
    }

    /** Delivers one envelope synchronously. Package-private: tests and the bus task both use it. */
    void deliver(EventEnvelope envelope) {
        if (envelope == null) return;
        long now = System.currentTimeMillis();
        try { ledger.purge(now - PluginContract.DEDUPE_RETENTION_MS); } catch (RuntimeException ignored) { /* maintenance is best effort */ }
        try { results.purgeResults(now - RESULTS_RETENTION_MS, RESULTS_KEEP_PER_PLUGIN); } catch (RuntimeException ignored) { /* maintenance is best effort */ }
        for (BuiltinPlugin plugin : plugins) {
            if (!subscribes(plugin, envelope.type)) continue;
            if (!prefs.canReceive(plugin.id())) continue; // no claim left behind -> redelivered after re-enable
            if (!ledger.recordIfAbsent(plugin.id(), envelope.dedupeKey, now)) continue; // already processed
            boolean delivered = invoke(plugin, envelope);
            if (!delivered) {
                ledger.release(plugin.id(), envelope.dedupeKey); // failure recovery (D-01)
                prefs.recordFailure(plugin.id(), now);
            }
        }
    }

    private boolean subscribes(BuiltinPlugin plugin, String type) {
        List<String> subscriptions = plugin.eventSubscriptions();
        if (subscriptions == null) return false;
        for (String subscribed : subscriptions) if (type.equals(subscribed)) return true;
        return false;
    }

    private boolean invoke(final BuiltinPlugin plugin, final EventEnvelope envelope) {
        final PluginContext context = contextFor(plugin.id());
        final Future<Boolean> pending = handlers.submit(new java.util.concurrent.Callable<Boolean>() {
            @Override public Boolean call() {
                plugin.onEvent(context, envelope);
                return Boolean.TRUE;
            }
        });
        try {
            return pending.get(HANDLER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception failure) {
            pending.cancel(true);
            return false;
        }
    }

    /** Synchronous test entry point: runs delivery on the caller thread. */
    void dispatchNow(EventEnvelope envelope) { deliver(envelope); }

    List<BuiltinPlugin> pluginsSnapshot() { return plugins; }

    PluginPrefs prefs() { return prefs; }

    CampusNoticeStore store() { return store; }

    void shutdown() {
        bus.shutdown();
        handlers.shutdownNow();
    }

    static String describe(EventEnvelope envelope) {
        return String.format(Locale.ROOT, "%s/%s", envelope.type, envelope.dedupeKey);
    }

    static Context appContextOf(Context context) { return context.getApplicationContext(); }

    static ConcurrentHashMap<String, PluginDispatcher> newRegistry() { return new ConcurrentHashMap<String, PluginDispatcher>(); }
}
