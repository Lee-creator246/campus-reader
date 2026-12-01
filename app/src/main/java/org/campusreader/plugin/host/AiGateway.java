package org.campusreader.plugin.host;

import org.campusreader.plugin.PluginManifest;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Host-side implementation of the {@code ai.invoke} bridge channel. Plugins never see the API
 * key: the host loads its own settings, applies the plugin's declared purposes and per-plugin
 * daily quota, reserves one platform attempt, and returns only the bounded JSON result.
 * Every call is recorded in the plugin's run log (id, purpose, outcome) without prompt text.
 */
public final class AiGateway {
    static final int MAX_RESULT_BYTES = 16384;

    private final android.content.Context app;
    private final String profile;
    private final PluginLogStore logs;

    public AiGateway(android.content.Context context, String profile, PluginLogStore logs) {
        this.app = context.getApplicationContext();
        this.profile = profile;
        this.logs = logs;
    }

    /** Refusal carrying a bridge code (the JS side turns this into a catchable Error). */
    public static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        public final String code;

        public Refused(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    public String invoke(String pluginId, PluginManifest manifest, String purpose, String instruction,
                         String sourceText, long timeoutMillis) throws Refused {
        if (manifest.ai == null || manifest.ai.purposes == null || !manifest.ai.purposes.contains(purpose)) {
            throw new Refused("POLICY_DENIED", "插件未声明该 AI 用途");
        }
        if (instruction == null || !instruction.toLowerCase(java.util.Locale.ROOT).contains("json")) {
            throw new Refused("BAD_ARGUMENT", "AI 指令必须要求返回 JSON");
        }
        if (sourceText == null || sourceText.trim().isEmpty()) {
            throw new Refused("BAD_ARGUMENT", "缺少待分析文本");
        }
        if (sourceText.length() > org.campusreader.reader.AiPolicy.MAX_CONTEXT_CHARS) {
            throw new Refused("BAD_ARGUMENT", "文本超过上下文上限");
        }
        org.campusreader.reader.AiSettings settings = new org.campusreader.reader.AiSettings(app, profile);
        org.campusreader.reader.AiSettings.Config config;
        try {
            config = settings.load();
        } catch (RuntimeException unavailable) {
            throw new Refused("UNAVAILABLE", "AI 密钥无法解密，请到设置重新填写");
        }
        if (config == null || !config.enabled) throw new Refused("UNAVAILABLE", "尚未启用 AI 服务");
        if (!consumePluginQuota(pluginId, manifest.ai.dailyQuota)) {
            throw new Refused("QUOTA_EXCEEDED", "插件今日 AI 次数已用完");
        }
        org.campusreader.reader.AiTransport.Cancellation cancellation = new org.campusreader.reader.AiTransport.Cancellation();
        org.campusreader.reader.AiTransport.Guard guard = new org.campusreader.reader.AiTransport.Guard() {
            @Override public void check() throws IOException {
                if (Thread.currentThread().isInterrupted()) throw new IOException("CANCELLED");
            }
        };
        if (!settings.reserve(config)) throw new Refused("QUOTA_EXCEEDED", "平台今日 AI 次数已用完");
        try {
            String result = org.campusreader.reader.AiTransport.requestJson(config, instruction, sourceText,
                    cancellation, guard);
            if (result == null) throw new Refused("UNAVAILABLE", "服务未返回内容");
            if (result.getBytes(StandardCharsets.UTF_8).length > MAX_RESULT_BYTES) {
                throw new Refused("UNAVAILABLE", "服务返回内容超过上限");
            }
            new org.json.JSONObject(result); // must be a JSON object; plugins cannot smuggle prose
            if (logs != null) logs.append(pluginId, "info", "ai.invoke " + purpose + " ok");
            return result;
        } catch (Refused refused) {
            if (logs != null) logs.append(pluginId, "warn", "ai.invoke " + purpose + " " + refused.code);
            throw refused;
        } catch (Throwable failure) {
            if (logs != null) logs.append(pluginId, "warn", "ai.invoke " + purpose + " failed");
            String name = failure.getClass().getSimpleName();
            throw new Refused("UNAVAILABLE", "AI 调用失败：" + name);
        }
    }

    /** Per-plugin daily counter stored in plugin_state so uninstall wipes it with the plugin. */
    private boolean consumePluginQuota(String pluginId, int limit) {
        if (limit <= 0) return false;
        org.campusreader.notices.CampusNoticeStore store =
                new org.campusreader.notices.CampusNoticeStore(app, profile);
        String key = "ai.count." + new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
                .format(new java.util.Date());
        try {
            String raw = store.pluginState(pluginId, key);
            int used = 0;
            if (raw != null) {
                try { used = Integer.parseInt(raw.trim()); } catch (NumberFormatException ignored) { used = 0; }
            }
            if (used >= limit) return false;
            store.putPluginState(pluginId, key, String.valueOf(used + 1), System.currentTimeMillis());
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Declared fetch domains for the plugin (used by the network bridge channel). */
    public static List<String> declaredDomains(PluginManifest manifest) {
        List<String> domains = new ArrayList<String>();
        if (manifest.sources == null) return domains;
        for (PluginManifest.SourceDecl source : manifest.sources) {
            if (source.fetch == null || source.fetch.domains == null) continue;
            for (String domain : source.fetch.domains) {
                String value = domain == null ? "" : domain.trim();
                if (value.isEmpty()) continue;
                domains.add(value.toLowerCase(java.util.Locale.ROOT));
            }
        }
        return domains;
    }

    static long now() { return System.currentTimeMillis(); }

    static File unused() { return null; }
}
