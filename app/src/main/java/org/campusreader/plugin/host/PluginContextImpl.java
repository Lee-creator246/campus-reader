package org.campusreader.plugin.host;

import android.content.Context;
import android.util.Log;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.InfoItem;
import org.campusreader.plugin.InfoPatch;
import org.campusreader.plugin.InfoQuery;
import org.campusreader.plugin.PatchOutcome;
import org.campusreader.plugin.PluginContext;

import java.util.List;

/**
 * Per-plugin view of the platform. Every channel is bounded and attributed to the plugin's
 * id; the events channel validates envelopes against BCPP §4 before they reach the bus.
 */
final class PluginContextImpl implements PluginContext {
    private static final int LOG_LIMIT = 512;
    private static final int STATE_KEY_LIMIT = 256;

    private final String pluginId;
    private final CampusNoticeStore store;
    private final StoreNotices notices;
    private final StorePatchSink patch;
    private final StoreEventDedupeLedger ledger;
    private final PluginDispatcher dispatcher;

    PluginContextImpl(String pluginId, CampusNoticeStore store, StoreNotices notices,
                      StorePatchSink patch, StoreEventDedupeLedger ledger, PluginDispatcher dispatcher) {
        this.pluginId = pluginId;
        this.store = store;
        this.notices = notices;
        this.patch = patch;
        this.ledger = ledger;
        this.dispatcher = dispatcher;
    }

    @Override public String pluginId() { return pluginId; }

    @Override public Log log() {
        final String tag = "plugin:" + pluginId;
        return new Log() {
            @Override public void write(String level, String message) {
                if (message == null) message = "";
                String trimmed = message.length() > LOG_LIMIT ? message.substring(0, LOG_LIMIT) : message;
                if ("error".equals(level)) android.util.Log.e(tag, trimmed);
                else if ("warn".equals(level)) android.util.Log.w(tag, trimmed);
                else android.util.Log.i(tag, trimmed);
            }
        };
    }

    @Override public Store store() {
        final String owner = pluginId;
        return new Store() {
            @Override public String get(String key) { return store.pluginState(owner, checkKey(key)); }
            @Override public void put(String key, String value) { store.putPluginState(owner, checkKey(key), value, System.currentTimeMillis()); }
            @Override public void remove(String key) { store.removePluginState(owner, checkKey(key)); }
            @Override public java.util.List<String> keys(String prefix) {
                return store.pluginStateKeys(owner, prefix == null ? "" : prefix);
            }
        };
    }

    @Override public Notices notices() { return notices; }

    @Override public Patch patch() { return patch; }

    @Override public Events events() {
        return new Events() {
            @Override public void emit(EventEnvelope envelope) {
                if (envelope == null) throw new IllegalArgumentException("Missing envelope");
                envelope.validate(); // plugin events must carry their own plugin id; platform types are rejected
                dispatcher.enqueue(envelope);
            }
        };
    }

    List<InfoItem> listForTest(InfoQuery query) { return notices.list(query); }

    private static String checkKey(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Missing state key");
        if (key.length() > STATE_KEY_LIMIT) throw new IllegalArgumentException("State key too long");
        return key;
    }
}
