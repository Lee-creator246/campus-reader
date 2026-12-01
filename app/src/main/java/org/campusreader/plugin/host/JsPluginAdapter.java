package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.plugin.BuiltinPlugin;
import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.PluginContext;
import org.campusreader.plugin.runtime.JsRuntime;
import org.campusreader.plugin.runtime.JsBridge;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Adapter that exposes one installed JavaScript plugin to the dispatcher under the same
 * {@link BuiltinPlugin} contract builtins use. The QuickJS runtime is created lazily on first
 * use, bounded (memory, stack, evaluation timeout), and closed on unload; handler failures are
 * rethrown so the dispatcher can release the dedupe claim and count a failure toward the breaker.
 */
final class JsPluginAdapter implements BuiltinPlugin {
    private static final long MEMORY_LIMIT = 32L * 1024 * 1024;
    private static final long STACK_LIMIT = 512L * 1024;
    private static final long TIMEOUT_MS = 5000;

    private final Context app;
    private final String profile;
    private final InstalledPlugin plugin;
    private final PluginLogStore logs;
    private final AiGateway ai;
    private final List<String> subscriptions;
    private JsRuntime runtime;
    private JsPluginBridge bridge;
    private String lastLoadError = "";

    JsPluginAdapter(Context context, String profile, InstalledPlugin plugin, PluginLogStore logs, AiGateway ai) {
        this.app = context.getApplicationContext();
        this.profile = profile;
        this.plugin = plugin;
        this.logs = logs;
        this.ai = ai;
        List<String> subs = new ArrayList<String>();
        if (plugin.manifest.events != null && plugin.manifest.events.subscribe != null) {
            subs.addAll(plugin.manifest.events.subscribe);
        }
        this.subscriptions = subs;
    }

    @Override public String id() { return plugin.id; }

    @Override public List<String> eventSubscriptions() { return subscriptions; }

    @Override public void onLoad(PluginContext context) {
        ensureRuntime(context);
    }

    @Override public void onEvent(PluginContext context, EventEnvelope event) {
        ensureRuntime(context);
        String hook = plugin.manifest.hooks == null ? null : plugin.manifest.hooks.onEvent;
        if (hook == null) return;
        String args;
        try {
            args = new JSONArray().put(contextJson()).put(new JSONObject(event.toJson())).toString();
        } catch (Exception unavailable) {
            throw new IllegalStateException("event serialization failed");
        }
        jsCall(hook, args);
    }

    @Override public void onUnload() {
        JsRuntime active = runtime;
        runtime = null;
        bridge = null;
        if (active != null) {
            String hook = plugin.manifest.hooks == null ? null : plugin.manifest.hooks.onUnload;
            if (hook != null) {
                try {
                    jsCallOn(active, hook, "[" + contextJsonAsText() + "]");
                } catch (RuntimeException ignored) {
                    // Unload hooks are best effort; the runtime is closed either way.
                }
            }
            try { active.close(); } catch (RuntimeException ignored) { /* already closed */ }
        }
    }

    String lastLoadError() { return lastLoadError; }

    private void ensureRuntime(PluginContext context) {
        if (runtime != null && !runtime.isClosed()) return;
        String script;
        try {
            script = PluginRegistry.readText(plugin.mainScript());
        } catch (RuntimeException unreadable) {
            throw new IllegalStateException("plugin script unreadable");
        }
        if (script.isEmpty()) {
            lastLoadError = "main.js 为空";
            throw new IllegalStateException("plugin script empty");
        }
        JsRuntime created = JsRuntime.create(MEMORY_LIMIT, STACK_LIMIT, TIMEOUT_MS);
        JsPluginBridge createdBridge = new JsPluginBridge(app, plugin, context, logs, ai);
        try {
            created.start(createdBridge);
            created.loadScript(script, "main.js");
        } catch (Exception failure) {
            lastLoadError = failure.getMessage() == null ? "load failed" : failure.getMessage();
            try { created.close(); } catch (RuntimeException ignored) { /* nothing to release */ }
            if (logs != null) logs.append(plugin.id, "error", "load failed: " + lastLoadError);
            throw failure;
        }
        runtime = created;
        bridge = createdBridge;
        String loadHook = plugin.manifest.hooks == null ? null : plugin.manifest.hooks.onLoad;
        if (loadHook != null) {
            // ui.register is only legal inside onLoad (BCPP/Bridge v1).
            createdBridge.enterLoadPhase();
            try {
                jsCall(loadHook, "[" + contextJsonAsText() + "]");
            } finally {
                createdBridge.exitLoadPhase();
            }
        }
    }

    private void jsCall(String hook, String argsJsonArray) {
        JsRuntime active = runtime;
        if (active == null || active.isClosed()) throw new IllegalStateException("runtime unavailable");
        jsCallOn(active, hook, argsJsonArray);
    }

    private void jsCallOn(JsRuntime active, String hook, String argsJsonArray) {
        try {
            active.invokeHook(hook, argsJsonArray);
        } catch (Exception failure) {
            throw new IllegalStateException("js hook failed: " + failure.getMessage());
        }
    }

    private String contextJson() {
        try {
            JSONObject json = new JSONObject();
            json.put("pluginId", plugin.id);
            json.put("pluginVersion", plugin.version);
            json.put("apiVersion", org.campusreader.plugin.PluginContract.API_VERSION);
            json.put("profile", profile);
            return json.toString();
        } catch (Exception unavailable) {
            return "{\"pluginId\":\"" + plugin.id + "\"}";
        }
    }

    private String contextJsonAsText() { return contextJson(); }
}
