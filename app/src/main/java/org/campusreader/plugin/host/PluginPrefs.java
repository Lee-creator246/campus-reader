package org.campusreader.plugin.host;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Per-profile plugin enable/disable state and failure history (circuit breaker, D-01 of the
 * lifecycle spec: 3 failures within 24h disables a plugin until manually re-enabled).
 * Stored in plain app-private preferences; no plugin identifiers are sensitive.
 * Corrupt or unreadable JSON degrades to factory defaults instead of crashing the host.
 */
public final class PluginPrefs {
    private static final String PREFS = "plugin-host";
    private static final int FAILURE_WINDOW_MS = 24 * 60 * 60 * 1000;
    private static final int FAILURE_LIMIT = 3;
    private static final int FAILURE_HISTORY_MAX = 10;

    private final SharedPreferences prefs;
    private final String profile;

    public PluginPrefs(Context context, String profile) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.profile = profile;
    }

    private String storageKey() { return "host:" + profile; }

    /** Whether the plugin may currently receive events (enabled and not tripped by the breaker). */
    public boolean canReceive(String pluginId) {
        JSONObject state = read();
        JSONObject plugin = state.optJSONObject("plugins") == null ? null : state.optJSONObject("plugins").optJSONObject(pluginId);
        if (plugin == null) return defaultEnabled(pluginId);
        if (!plugin.optBoolean("enabled", defaultEnabled(pluginId))) return false;
        return failures(plugin).size() < FAILURE_LIMIT;
    }

    public boolean isEnabled(String pluginId) {
        JSONObject state = read();
        JSONObject plugin = state.optJSONObject("plugins") == null ? null : state.optJSONObject("plugins").optJSONObject(pluginId);
        return plugin != null && plugin.optBoolean("enabled", defaultEnabled(pluginId));
    }

    /** User action; clears the breaker as a side effect. */
    public void setEnabled(String pluginId, boolean enabled) {
        try {
            JSONObject state = read();
            JSONObject plugins = state.optJSONObject("plugins");
            if (plugins == null) { plugins = new JSONObject(); state.put("plugins", plugins); }
            JSONObject plugin = plugins.optJSONObject(pluginId);
            if (plugin == null) { plugin = new JSONObject(); plugins.put(pluginId, plugin); }
            plugin.put("enabled", enabled);
            plugin.put("failures", new JSONArray());
            save(state);
        } catch (Exception ignored) { /* prefs stay usable */ }
    }

    /** Records one delivery failure; history is bounded and window-scoped. */
    void recordFailure(String pluginId, long nowMs) {
        try {
            JSONObject state = read();
            JSONObject plugins = state.optJSONObject("plugins");
            if (plugins == null) { plugins = new JSONObject(); state.put("plugins", plugins); }
            JSONObject plugin = plugins.optJSONObject(pluginId);
            if (plugin == null) { plugin = new JSONObject(); plugins.put(pluginId, plugin); }
            List<Long> failures = failures(plugin);
            failures.add(nowMs);
            while (failures.size() > FAILURE_HISTORY_MAX) failures.remove(0);
            JSONArray array = new JSONArray();
            for (Long time : failures) array.put(time.longValue());
            if (!plugin.has("enabled")) plugin.put("enabled", defaultEnabled(pluginId));
            plugin.put("failures", array);
            save(state);
        } catch (Exception ignored) { /* prefs stay usable */ }
    }

    private List<Long> failures(JSONObject plugin) {
        List<Long> out = new ArrayList<Long>();
        JSONArray array = plugin.optJSONArray("failures");
        if (array != null) for (int i = 0; i < array.length(); i++) {
            long time = array.optLong(i, 0L);
            if (time > 0L) out.add(Long.valueOf(time));
        }
        // Drop failures outside the window; what remains is the breaker's evidence.
        long floor = System.currentTimeMillis() - FAILURE_WINDOW_MS;
        List<Long> fresh = new ArrayList<Long>();
        for (Long time : out) if (time.longValue() >= floor) fresh.add(time);
        return fresh;
    }

    private JSONObject read() {
        String raw = prefs.getString(storageKey(), "");
        if (raw == null || raw.isEmpty()) return new JSONObject();
        try {
            JSONObject state = new JSONObject(raw);
            if (!"plugin-host-prefs".equals(state.optString("kind"))) return new JSONObject();
            return state;
        } catch (Exception e) {
            return new JSONObject(); // corrupt state -> defaults, never crash
        }
    }

    private void save(JSONObject state) {
        try {
            state.put("kind", "plugin-host-prefs");
            state.put("v", 1);
            prefs.edit().putString(storageKey(), state.toString()).apply();
        } catch (Exception ignored) { /* prefs stay usable */ }
    }

    private static boolean defaultEnabled(String pluginId) { return false; }

    static int breakerLimit() { return FAILURE_LIMIT; }

    static long breakerWindowMs() { return FAILURE_WINDOW_MS; }

    static List<String> storedPluginIds(Context context, String profile) {
        SharedPreferences p = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<String> out = new ArrayList<String>();
        try {
            JSONObject state = new JSONObject(p.getString("host:" + profile, ""));
            JSONObject plugins = state.optJSONObject("plugins");
            if (plugins != null) {
                Iterator<String> keys = plugins.keys();
                while (keys.hasNext()) out.add(keys.next());
            }
        } catch (Exception ignored) { /* unreadable state yields an empty registry */ }
        return out;
    }
}
