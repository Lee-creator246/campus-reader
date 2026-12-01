package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.plugin.PluginContext;
import org.campusreader.plugin.PluginContract;
import org.json.JSONObject;

/**
 * Bridge handed to one plugin-owned web page ({@code ui.pages}). It reuses the exact same
 * {@link JsPluginBridge} the QuickJS adapters use, so permission checks, storage scoping, AI
 * purposes and error codes stay identical between scripts and pages; only the transport differs
 * (an {@code addJavascriptInterface} call instead of an embedded runtime).
 *
 * <p>The class lives in this package because {@code PluginDispatcher.contextFor} is package
 * private. It implements {@link java.io.Closeable} although the underlying synchronous bridge has
 * no resources of its own: closing only marks the page as gone so late JS calls cannot reach a
 * destroyed Activity.
 */
public final class PluginPageBridge implements java.io.Closeable {
    private final String profile;
    private final InstalledPlugin plugin;
    private final PluginLogStore logs;
    private final JsPluginBridge bridge;
    private volatile String lastErrorCode;
    private volatile boolean closed;

    private PluginPageBridge(String profile, InstalledPlugin plugin, PluginLogStore logs,
                             JsPluginBridge bridge) {
        this.profile = profile;
        this.plugin = plugin;
        this.logs = logs;
        this.bridge = bridge;
    }

    /** Opens a page bridge for an installed plugin; callers must {@link #close()} it on destroy. */
    public static PluginPageBridge open(Context context, String profile, InstalledPlugin plugin) {
        if (context == null) throw new IllegalArgumentException("context == null");
        if (plugin == null) throw new IllegalArgumentException("plugin == null");
        Context app = context.getApplicationContext();
        String activeProfile = profile == null || profile.isEmpty() ? "local" : profile;
        PluginLogStore logs = PluginLogStore.open(app);
        AiGateway ai = new AiGateway(app, activeProfile, logs);
        PluginContext pluginContext = PluginHost.dispatcherFor(app, activeProfile).contextFor(plugin.id);
        JsPluginBridge bridge = new JsPluginBridge(app, plugin, pluginContext, logs, ai);
        return new PluginPageBridge(activeProfile, plugin, logs, bridge);
    }

    /**
     * Runs one bridge operation on the calling thread and always returns a JSON string. Success
     * returns the operation payload verbatim (for example {@code null} for a missing storage key);
     * a rejected operation returns {@code {"ok":false,"error":{"code","message"}}}.
     */
    public String call(String op, String argsJson) {
        if (closed) {
            lastErrorCode = "UNAVAILABLE";
            return errorEnvelope("UNAVAILABLE", "页面已关闭");
        }
        lastErrorCode = null;
        String result;
        try {
            result = bridge.call(op, argsJson);
        } catch (RuntimeException unexpected) {
            lastErrorCode = "UNAVAILABLE";
            if (logs != null) {
                logs.append(plugin.id, "warn", "page bridge failed: " + unexpected.getClass().getSimpleName());
            }
            return errorEnvelope("UNAVAILABLE", "宿主处理失败");
        }
        if (result != null) return result;
        String failure = bridge.lastError();
        String code = errorCodeOf(failure);
        String message = errorMessageOf(failure);
        lastErrorCode = code;
        return errorEnvelope(code, message);
    }

    /** Error code of the most recent {@link #call} that failed, or {@code null} when it succeeded. */
    public String lastErrorCode() {
        return lastErrorCode;
    }

    /** Bridge context exposed to the page as {@code window.bcpp.context}. */
    public String contextJson() {
        try {
            JSONObject json = new JSONObject();
            json.put("pluginId", plugin.id);
            json.put("pluginVersion", plugin.version);
            json.put("profile", profile);
            json.put("apiVersion", PluginContract.API_VERSION);
            return json.toString();
        } catch (Exception unavailable) {
            return "{\"pluginId\":\"" + plugin.id + "\"}";
        }
    }

    @Override public void close() {
        closed = true;
    }

    private static String errorEnvelope(String code, String message) {
        try {
            JSONObject error = new JSONObject();
            error.put("code", code == null || code.isEmpty() ? "UNAVAILABLE" : code);
            error.put("message", message == null ? "页面桥不可用" : message);
            return new JSONObject().put("ok", false).put("error", error).toString();
        } catch (Exception broken) {
            return "{\"ok\":false,\"error\":{\"code\":\"UNAVAILABLE\",\"message\":\"页面桥不可用\"}}";
        }
    }

    private static String errorCodeOf(String failureJson) {
        try {
            String code = new JSONObject(failureJson).optString("code", "");
            return code.isEmpty() ? "UNAVAILABLE" : code;
        } catch (Exception broken) {
            return "UNAVAILABLE";
        }
    }

    private static String errorMessageOf(String failureJson) {
        try {
            String message = new JSONObject(failureJson).optString("message", "");
            return message.isEmpty() ? "页面桥不可用" : message;
        } catch (Exception broken) {
            return "页面桥不可用";
        }
    }
}
