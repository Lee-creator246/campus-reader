package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.InfoItem;
import org.campusreader.plugin.InfoPatch;
import org.campusreader.plugin.InfoQuery;
import org.campusreader.plugin.PatchOutcome;
import org.campusreader.plugin.PluginContext;
import org.campusreader.plugin.PluginContract;
import org.campusreader.plugin.PluginEventType;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginPermission;
import org.campusreader.plugin.PluginProducer;
import org.campusreader.plugin.runtime.JsBridge;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Per-plugin JS bridge (BCPP/Bridge v1). Every channel checks the plugin's declared permissions
 * before touching platform data; rejections return {@code null} plus a bridge error JSON, which the
 * runtime turns into a catchable JS error. The bridge is synchronous: the host finishes all
 * blocking work before returning, so a plugin never observes a half-finished host operation.
 *
 * <p>Operation names and argument shapes follow {@code dev-ecosystem/docs/BCPP_JS_ABI.md}, which is
 * the contract the TypeScript SDK and the sample plugins are written against. Legacy v1 aliases
 * ({@code store.put}/{@code store.remove}/{@code notices.suggestPatch}) are accepted as well.
 */
final class JsPluginBridge implements JsBridge {
    private static final int MAX_FETCH_BYTES = 5 * 1024 * 1024;
    private static final int MAX_STORE_VALUE_BYTES = 8 * 1024;
    private static final int MAX_STORE_KEYS = 1000;
    private static final long FETCH_TIMEOUT_SECONDS = 15;
    private static final OkHttpClient FETCH_CLIENT = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(FETCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(FETCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build();

    private final Context app;
    private final InstalledPlugin plugin;
    private final PluginContext context;
    private final PluginLogStore logs;
    private final AiGateway ai;
    private volatile boolean loadPhase;
    private volatile String lastError = describeError("UNAVAILABLE", "bridge unavailable");

    JsPluginBridge(Context context, InstalledPlugin plugin, PluginContext pluginContext,
                   PluginLogStore logs, AiGateway ai) {
        this.app = context.getApplicationContext();
        this.plugin = plugin;
        this.context = pluginContext;
        this.logs = logs;
        this.ai = ai;
    }

    /** {@code ui.register} is only legal while the host runs the plugin's {@code onLoad} hook. */
    void enterLoadPhase() { loadPhase = true; }

    void exitLoadPhase() { loadPhase = false; }

    @Override public String lastError() { return lastError; }

    @Override public String call(String op, String argsJson) {
        JSONObject args;
        try {
            args = argsJson == null || argsJson.trim().isEmpty() ? new JSONObject() : new JSONObject(argsJson);
        } catch (Exception invalid) {
            return reject("BAD_ARGUMENT", "桥参数不是合法 JSON");
        }
        try {
            if ("log.write".equals(op)) return log(args);
            if ("store.get".equals(op)) return storeGet(args);
            if ("store.set".equals(op) || "store.put".equals(op)) return storeSet(args);
            if ("store.delete".equals(op) || "store.remove".equals(op)) return storeDelete(args);
            if ("store.keys".equals(op)) return storeKeys(args);
            if ("notices.get".equals(op)) return noticesGet(args);
            if ("notices.list".equals(op)) return noticesList(args);
            if ("patch.submit".equals(op) || "notices.suggestPatch".equals(op)) return patchSubmit(args);
            if ("events.emit".equals(op)) return eventsEmit(args);
            if ("ai.invoke".equals(op)) return aiInvoke(args);
            if ("fetch.request".equals(op)) return fetch(args);
            if ("schedule.query".equals(op)) return scheduleQuery(args);
            if ("ui.register".equals(op)) return uiRegister(args);
            return reject("BAD_ARGUMENT", "未知桥操作：" + op);
        } catch (Refusal refusal) {
            return reject(refusal.code, refusal.getMessage());
        } catch (PluginBridgeException rejected) {
            return reject(rejected.error().code.name(), rejected.error().message);
        } catch (RuntimeException unexpected) {
            if (logs != null) logs.append(plugin.id, "warn", op + " failed: " + unexpected.getClass().getSimpleName());
            return reject("UNAVAILABLE", "宿主处理失败");
        }
    }

    private static final class Refusal extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;

        Refusal(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private String reject(String code, String message) {
        lastError = describeError(code, message);
        return null;
    }

    private boolean allowed(PluginPermission permission) {
        return plugin.manifest.permissions != null && plugin.manifest.permissions.contains(permission);
    }

    private void require(PluginPermission permission) throws Refusal {
        if (!allowed(permission)) throw new Refusal("NOT_AUTHORIZED", "缺少权限：" + permission.wire());
    }

    private static String requireKey(JSONObject args) throws Refusal {
        String key = args.optString("key", "");
        if (key.isEmpty() || key.length() > 256) throw new Refusal("BAD_ARGUMENT", "状态键不合法");
        return key;
    }

    private String log(JSONObject args) throws Refusal {
        String level = args.optString("level", "info");
        String message = args.optString("message", "");
        if (message.length() > 2000) message = message.substring(0, 2000);
        if (logs != null) logs.append(plugin.id, level, message);
        return "{\"ok\":true}";
    }

    private String storeGet(JSONObject args) throws Refusal {
        require(PluginPermission.STORAGE);
        String value = context.store().get(requireKey(args));
        return value == null ? "null" : JSONObject.quote(value);
    }

    private String storeSet(JSONObject args) throws Refusal {
        require(PluginPermission.STORAGE);
        String key = requireKey(args);
        String value = args.optString("value", "");
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_STORE_VALUE_BYTES) {
            throw new Refusal("BAD_ARGUMENT", "状态值超过 8 KiB");
        }
        context.store().put(key, value);
        return "{\"ok\":true}";
    }

    private String storeDelete(JSONObject args) throws Refusal {
        require(PluginPermission.STORAGE);
        String key = requireKey(args);
        context.store().remove(key);
        return "{\"ok\":true,\"deleted\":true}";
    }

    private String storeKeys(JSONObject args) throws Refusal {
        require(PluginPermission.STORAGE);
        String prefix = args.optString("prefix", "");
        List<String> keys = context.store().keys(prefix);
        List<String> sorted = new ArrayList<String>(keys);
        java.util.Collections.sort(sorted);
        if (sorted.size() > MAX_STORE_KEYS) sorted = sorted.subList(0, MAX_STORE_KEYS);
        try {
            return new JSONObject().put("keys", new JSONArray(sorted)).toString();
        } catch (org.json.JSONException broken) {
            throw new Refusal("UNAVAILABLE", "键列表无法编码");
        }
    }

    private String noticesGet(JSONObject args) throws Refusal {
        require(PluginPermission.NOTICES_READ_METADATA);
        String source = args.optString("source", "");
        String stableId = args.optString("stableId", "");
        if (source.isEmpty() || stableId.isEmpty()) throw new Refusal("BAD_ARGUMENT", "缺少通知标识");
        InfoItem item = context.notices().get(source, stableId);
        if (item == null) throw new Refusal("UNAVAILABLE", "找不到该通知");
        return project(item);
    }

    private String noticesList(JSONObject args) throws Refusal {
        require(PluginPermission.NOTICES_READ_METADATA);
        InfoQuery query;
        try {
            query = InfoQuery.fromJson(args.toString());
        } catch (IllegalArgumentException invalid) {
            throw new Refusal("BAD_ARGUMENT", "查询条件不合法");
        }
        List<InfoItem> items = context.notices().list(query);
        JSONArray array = new JSONArray();
        if (items != null) {
            for (InfoItem item : items) array.put(projectObject(item));
        }
        try {
            return new JSONObject().put("items", array).put("nextCursor", JSONObject.NULL).toString();
        } catch (org.json.JSONException broken) {
            throw new Refusal("UNAVAILABLE", "通知列表无法编码");
        }
    }

    /** Body text is only projected when the plugin may read bodies (BCPP permission split). */
    private JSONObject projectObject(InfoItem item) {
        JSONObject json;
        try {
            json = new JSONObject(item.toJson());
        } catch (Exception broken) {
            return new JSONObject();
        }
        if (!allowed(PluginPermission.NOTICES_READ_BODY)) json.remove("bodyText");
        return json;
    }

    private String project(InfoItem item) { return projectObject(item).toString(); }

    private String patchSubmit(JSONObject args) throws Refusal {
        require(PluginPermission.NOTICES_PATCH);
        InfoPatch patch;
        try {
            patch = InfoPatch.fromJson(args.toString());
        } catch (IllegalArgumentException invalid) {
            throw new Refusal("BAD_ARGUMENT", "补丁不符合 BCPP 数据契约");
        }
        PatchOutcome outcome = context.patch().submit(patch);
        try {
            return new JSONObject()
                    .put("status", outcome.name())
                    .put("appliedAtMs", System.currentTimeMillis())
                    .toString();
        } catch (org.json.JSONException broken) {
            throw new Refusal("UNAVAILABLE", "补丁结果无法编码");
        }
    }

    private String eventsEmit(JSONObject args) throws Refusal {
        String type = args.optString("type", "");
        String prefix = "plugin:" + plugin.id + ":";
        if (!PluginEventType.isValidCustom(type, plugin.id)) {
            throw new Refusal(type == null || !type.startsWith(prefix)
                    ? "POLICY_DENIED" : "BAD_ARGUMENT",
                    "插件只能发布 plugin:" + plugin.id + ":<name> 形式的事件");
        }
        JSONObject payload = args.optJSONObject("payload");
        String payloadJson = payload == null ? "{}" : payload.toString();
        String eventId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        EventEnvelope envelope;
        try {
            envelope = EventEnvelope.builder()
                    .eventId(eventId)
                    .type(type)
                    .occurredAtMs(now)
                    .expiresAtMs(now + PluginContract.EVENT_TTL_MS)
                    .producer(new PluginProducer(plugin.id, plugin.version))
                    .dedupeKey(type + ":" + shortDigest(payloadJson))
                    .payload(asMap(payload))
                    .build();
            envelope.validate();
        } catch (RuntimeException invalid) {
            throw new Refusal("BAD_ARGUMENT", "事件不符合 BCPP 事件契约");
        }
        context.events().emit(envelope);
        try {
            return new JSONObject().put("ok", true).put("eventId", eventId).toString();
        } catch (org.json.JSONException broken) {
            throw new Refusal("UNAVAILABLE", "事件结果无法编码");
        }
    }

    private static java.util.Map<String, Object> asMap(JSONObject payload) {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<String, Object>();
        if (payload == null) return map;
        java.util.Iterator<String> keys = payload.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            map.put(key, payload.opt(key));
        }
        return map;
    }

    private static String shortDigest(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 8; i++) out.append(String.format(Locale.ROOT, "%02x", bytes[i]));
            return out.toString();
        } catch (Exception unavailable) {
            return Integer.toHexString(text.hashCode());
        }
    }

    private String aiInvoke(JSONObject args) {
        String purpose = args.optString("purpose", "");
        String instruction = args.optString("instruction", "");
        String exactText = args.optString("exactText", args.optString("text", ""));
        if (!allowed(PluginPermission.AI_INVOKE)) {
            return aiFailure("NOT_AUTHORIZED", "缺少权限：ai.invoke");
        }
        try {
            String json = ai.invoke(plugin.id, plugin.manifest, purpose, instruction, exactText, 30000L);
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("json", new JSONObject(json));
            JSONObject usage = new JSONObject();
            usage.put("remainingToday", -1);
            result.put("usage", usage);
            return result.toString();
        } catch (AiGateway.Refused refused) {
            return aiFailure(refused.code, refused.getMessage());
        } catch (org.json.JSONException invalid) {
            return aiFailure("UNAVAILABLE", "服务返回内容不是 JSON");
        }
    }

    private static String aiFailure(String code, String message) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", new JSONObject().put("code", code).put("message", message))
                    .toString();
        } catch (org.json.JSONException broken) {
            return "{\"ok\":false,\"error\":{\"code\":\"UNAVAILABLE\",\"message\":\"\"}}";
        }
    }

    private String fetch(JSONObject args) throws Refusal {
        require(PluginPermission.NETWORK_FETCH);
        String address = args.optString("url", "").trim();
        if (address.isEmpty()) throw new Refusal("BAD_ARGUMENT", "缺少 URL");
        URI uri;
        try {
            uri = URI.create(address);
        } catch (RuntimeException invalid) {
            throw new Refusal("BAD_ARGUMENT", "URL 不合法");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) throw new Refusal("POLICY_DENIED", "只允许 HTTPS 请求");
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        List<String> domains = AiGateway.declaredDomains(plugin.manifest);
        boolean declared = false;
        for (String domain : domains) {
            if (host.equals(domain)) { declared = true; break; }
        }
        if (!declared) throw new Refusal("POLICY_DENIED", "该域名未在 manifest 中声明");
        if (PluginContract.isBlacklistedHost(host)) {
            throw new Refusal("POLICY_DENIED", "校园门户域名禁止插件访问");
        }
        long maxBytes = args.optLong("maxBytes", MAX_FETCH_BYTES);
        if (maxBytes <= 0 || maxBytes > MAX_FETCH_BYTES) maxBytes = MAX_FETCH_BYTES;
        Request request = new Request.Builder().url(address).get().build();
        try (Response response = FETCH_CLIENT.newCall(request).execute()) {
            ResponseBody body = response.body();
            String text = "";
            boolean truncated = false;
            if (body != null) {
                byte[] bytes = body.bytes();
                if (bytes.length > MAX_FETCH_BYTES) throw new Refusal("BAD_ARGUMENT", "响应超过 5 MiB 上限");
                if (bytes.length > maxBytes) {
                    text = new String(bytes, 0, (int) maxBytes, StandardCharsets.UTF_8);
                    truncated = true;
                } else {
                    text = new String(bytes, StandardCharsets.UTF_8);
                }
            }
            try {
                return new JSONObject()
                        .put("status", response.code())
                        .put("headers", new JSONObject())
                        .put("bodyText", text)
                        .put("truncated", truncated)
                        .put("finalUrl", address)
                        .toString();
            } catch (org.json.JSONException broken) {
                throw new Refusal("UNAVAILABLE", "响应无法编码");
            }
        } catch (IOException failure) {
            throw new Refusal("UNAVAILABLE", "网络请求失败");
        }
    }

    private String scheduleQuery(JSONObject args) throws Refusal {
        require(PluginPermission.SCHEDULE_CREATE);
        String taskId = args.optString("taskId", "");
        if (taskId.isEmpty() || taskId.length() > 64) throw new Refusal("BAD_ARGUMENT", "任务标识不合法");
        // Schedule proposals are advisory only (D-04): the platform keeps no materialised calendar,
        // so the host answers with a stable "not scheduled yet" record instead of inventing one.
        try {
            return new JSONObject()
                    .put("taskId", taskId)
                    .put("lastRunAtMs", JSONObject.NULL)
                    .put("nextRunAtMs", JSONObject.NULL)
                    .put("running", false)
                    .toString();
        } catch (org.json.JSONException broken) {
            throw new Refusal("UNAVAILABLE", "任务状态无法编码");
        }
    }

    private String uiRegister(JSONObject args) throws Refusal {
        if (!loadPhase) throw new Refusal("POLICY_DENIED", "ui.register 只能在 onLoad 中调用");
        int registered = 0;
        boolean badges = args.optBoolean("badges", false);
        if (badges) {
            require(PluginPermission.UI_BADGES);
            registered++;
        }
        JSONArray sections = args.optJSONArray("detailSections");
        if (sections != null && sections.length() > 0) {
            require(PluginPermission.UI_DETAIL_SECTIONS);
            if (sections.length() > 3) throw new Refusal("BAD_ARGUMENT", "detailSections 最多 3 个");
            registered += sections.length();
        }
        JSONArray settings = args.optJSONArray("settingsSchema");
        if (settings != null && settings.length() > 0) {
            require(PluginPermission.UI_SETTINGS);
            if (settings.length() > 12) throw new Refusal("BAD_ARGUMENT", "settingsSchema 最多 12 项");
            registered += settings.length();
        }
        if (context.store() != null) {
            context.store().put("ui.registration", args.toString());
        }
        try {
            return new JSONObject().put("ok", true).put("registered", registered).toString();
        } catch (org.json.JSONException broken) {
            throw new Refusal("UNAVAILABLE", "UI 声明无法编码");
        }
    }

    static String describeError(String code, String message) {
        try {
            return new JSONObject().put("code", code).put("message", message == null ? "" : message).toString();
        } catch (org.json.JSONException unavailable) {
            return "{\"code\":\"UNAVAILABLE\",\"message\":\"bridge error\"}";
        }
    }
}
