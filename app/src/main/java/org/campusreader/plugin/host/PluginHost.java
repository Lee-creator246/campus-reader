package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.plugin.BuiltinPlugin;
import org.campusreader.plugin.EventEnvelope;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Host facade: per-profile dispatcher registry. The plugin list contains platform builtins
 * (D-05) plus every installed JavaScript plugin; call {@link #reload} after an install,
 * uninstall, enable or disable change so the dispatcher sees the new set and unloads removed
 * runtimes. Platform code calls {@link #publishNewNotices} after a sync; the dispatcher owns
 * delivery. Event envelopes are built by {@link NoticeEventPublisher}.
 */
public final class PluginHost {
    private static final ConcurrentHashMap<String, PluginDispatcher> DISPATCHERS = new ConcurrentHashMap<String, PluginDispatcher>();

    private PluginHost() { }

    /** Dispatcher for the profile; created lazily and cached per profile key. */
    public static PluginDispatcher dispatcherFor(Context context, String profile) {
        Context app = context.getApplicationContext();
        String key = profile == null ? "local" : profile;
        PluginDispatcher existing = DISPATCHERS.get(key);
        if (existing != null) return existing;
        CampusNoticeStore store = new CampusNoticeStore(app, key);
        PluginPrefs prefs = new PluginPrefs(app, key);
        List<BuiltinPlugin> registry = buildRegistry(app, key, store);
        PluginDispatcher created = new PluginDispatcher(store, registry, prefs);
        PluginDispatcher previous = DISPATCHERS.putIfAbsent(key, created);
        return previous != null ? previous : created;
    }

    /** Rebuilds the plugin list for the profile (install, uninstall, enable, disable). */
    public static void reload(Context context, String profile) {
        PluginDispatcher dispatcher = dispatcherFor(context, profile);
        String key = profile == null ? "local" : profile;
        dispatcher.setPlugins(buildRegistry(context.getApplicationContext(), key, dispatcher.store()));
    }

    private static List<BuiltinPlugin> buildRegistry(Context app, String profile, CampusNoticeStore store) {
        List<BuiltinPlugin> registry = new ArrayList<BuiltinPlugin>();
        registry.add(new BuiltinKeywordTagger(app, profile, store));
        PluginLogStore logs = PluginLogStore.open(app);
        AiGateway ai = new AiGateway(app, profile, logs);
        for (InstalledPlugin installed : PluginRegistry.installed(app)) {
            if (installed.isJsPlugin() && installed.engineAvailable) {
                registry.add(new JsPluginAdapter(app, profile, installed, logs, ai));
            }
        }
        return registry;
    }

    /** Platform entry point: publish notice.new for every key first inserted by a sync. */
    public static void publishNewNotices(Context context, String profile, List<NoticeKey> insertedKeys) {
        NoticeEventPublisher.publishNew(context, profile, insertedKeys);
    }

    /** Package-private test hook: deliver synchronously on the calling thread. */
    static void dispatchForTest(Context context, String profile, EventEnvelope envelope) {
        dispatcherFor(context, profile).dispatchNow(envelope);
    }

    static String profileKey(String profile) { return profile == null ? "local" : profile.toLowerCase(Locale.ROOT); }
}
