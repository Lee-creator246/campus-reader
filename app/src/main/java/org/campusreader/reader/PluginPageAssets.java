package org.campusreader.reader;

import java.util.Locale;

/**
 * Built-in documents served by the plugin page host under {@code https://<plugin-id>.plugin.local/}.
 * They live in the app, not in plugin packages: {@code /__app__/bridge.js} is the BCPP page SDK and
 * {@code /__app__/theme.css} mirrors the native ReaderUi design tokens.
 */
public final class PluginPageAssets {
    private PluginPageAssets() { }

    /** BCPP page SDK ({@code window.bcpp}). Served before the plugin's own scripts. */
    public static final String BRIDGE_JS = ""
            + "(function () {\n"
            + "  'use strict';\n"
            + "  if (window.bcpp) return;\n"
            + "  var pending = {};\n"
            + "  var sequence = 0;\n"
            + "  var host = window.CampusReaderPlugin;\n"
            + "  var context = { pluginId: '', pluginVersion: '', profile: '', apiVersion: 0 };\n"
            + "\n"
            + "  function parseContext() {\n"
            + "    try {\n"
            + "      if (host && typeof host.context === 'function') {\n"
            + "        var raw = host.context();\n"
            + "        if (raw && typeof raw === 'string') return JSON.parse(raw);\n"
            + "      }\n"
            + "    } catch (broken) { }\n"
            + "    return null;\n"
            + "  }\n"
            + "\n"
            + "  var declared = parseContext();\n"
            + "  if (declared) {\n"
            + "    context.pluginId = declared.pluginId ? String(declared.pluginId) : '';\n"
            + "    context.pluginVersion = declared.pluginVersion ? String(declared.pluginVersion) : '';\n"
            + "    context.profile = declared.profile ? String(declared.profile) : '';\n"
            + "    context.apiVersion = typeof declared.apiVersion === 'number' ? declared.apiVersion : 0;\n"
            + "  }\n"
            + "\n"
            + "  function bridgeError(code, message) {\n"
            + "    var error = new Error(message || code || 'bridge error');\n"
            + "    error.code = String(code || 'UNAVAILABLE');\n"
            + "    return error;\n"
            + "  }\n"
            + "\n"
            + "  function call(op, args) {\n"
            + "    return new Promise(function (resolve, reject) {\n"
            + "      if (!host || typeof host.call !== 'function') {\n"
            + "        reject(bridgeError('UNAVAILABLE', '宿主桥不可用'));\n"
            + "        return;\n"
            + "      }\n"
            + "      var name = op === undefined || op === null ? '' : String(op);\n"
            + "      if (!name) { reject(bridgeError('BAD_ARGUMENT', '缺少桥操作名')); return; }\n"
            + "      var payload = '{}';\n"
            + "      if (args !== undefined && args !== null) {\n"
            + "        try { payload = JSON.stringify(args); }\n"
            + "        catch (invalid) { reject(bridgeError('BAD_ARGUMENT', '桥参数无法序列化')); return; }\n"
            + "      }\n"
            + "      sequence = sequence % 1000000000 + 1;\n"
            + "      var requestId = String(sequence);\n"
            + "      pending[requestId] = { resolve: resolve, reject: reject };\n"
            + "      try { host.call(name, payload, requestId); }\n"
            + "      catch (unavailable) {\n"
            + "        delete pending[requestId];\n"
            + "        reject(bridgeError('UNAVAILABLE', '宿主桥不可用'));\n"
            + "      }\n"
            + "    });\n"
            + "  }\n"
            + "\n"
            + "  window.__bcppHostResolve = function (requestId, payload, errorCode) {\n"
            + "    var key = requestId === undefined || requestId === null ? '' : String(requestId);\n"
            + "    var entry = pending[key];\n"
            + "    if (!entry) return;\n"
            + "    delete pending[key];\n"
            + "    if (errorCode !== null && errorCode !== undefined && errorCode !== '') {\n"
            + "      entry.reject(bridgeError(String(errorCode), '桥操作被拒绝：' + String(errorCode)));\n"
            + "      return;\n"
            + "    }\n"
            + "    entry.resolve(payload);\n"
            + "  };\n"
            + "\n"
            + "  var storage = {\n"
            + "    get: function (key) { return call('store.get', { key: String(key) }); },\n"
            + "    set: function (key, value) {\n"
            + "      if (typeof value !== 'string') {\n"
            + "        return Promise.reject(bridgeError('BAD_ARGUMENT', 'storage.set 只接受字符串'));\n"
            + "      }\n"
            + "      return call('store.set', { key: String(key), value: value })\n"
            + "        .then(function () { return undefined; });\n"
            + "    },\n"
            + "    remove: function (key) {\n"
            + "      return call('store.delete', { key: String(key) })\n"
            + "        .then(function () { return undefined; });\n"
            + "    },\n"
            + "    keys: function (prefix) {\n"
            + "      var query = { prefix: prefix === undefined || prefix === null ? '' : String(prefix) };\n"
            + "      return call('store.keys', query).then(function (result) {\n"
            + "        return result && result.keys ? result.keys : [];\n"
            + "      });\n"
            + "    }\n"
            + "  };\n"
            + "\n"
            + "  var notices = {\n"
            + "    get: function (source, stableId) {\n"
            + "      return call('notices.get', { source: String(source), stableId: String(stableId) });\n"
            + "    },\n"
            + "    list: function (query) { return call('notices.list', query || {}); }\n"
            + "  };\n"
            + "\n"
            + "  var ai = {\n"
            + "    invoke: function (purpose, instruction, exactText) {\n"
            + "      return call('ai.invoke', {\n"
            + "        purpose: String(purpose),\n"
            + "        instruction: String(instruction),\n"
            + "        exactText: exactText === undefined || exactText === null ? '' : String(exactText)\n"
            + "      });\n"
            + "    }\n"
            + "  };\n"
            + "\n"
            + "  var log = {\n"
            + "    write: function (level, message) {\n"
            + "      return call('log.write', {\n"
            + "        level: String(level || 'info'),\n"
            + "        message: message === undefined || message === null ? '' : String(message)\n"
            + "      }).then(function () { return undefined; });\n"
            + "    }\n"
            + "  };\n"
            + "\n"
            + "  window.bcpp = {\n"
            + "    context: context,\n"
            + "    call: call,\n"
            + "    storage: storage,\n"
            + "    notices: notices,\n"
            + "    ai: ai,\n"
            + "    log: log\n"
            + "  };\n"
            + "})();\n";

    /**
     * App-consistent theme variables and minimal base styles. Variable names are a committed
     * contract shared with the sample pages; no dark-mode branch is provided because the host app
     * is a purely light Material theme.
     */
    public static final String THEME_CSS = ""
            + ":root{\n"
            + "  --reader-blue:#245bc4;\n"
            + "  --reader-ink:#19232d;\n"
            + "  --reader-muted:#56616f;\n"
            + "  --reader-bg:#f4f6f8;\n"
            + "  --reader-surface:#ffffff;\n"
            + "  --reader-card:#ffffff;\n"
            + "  --reader-line:#dce2e8;\n"
            + "  --reader-tint:#eaf0fc;\n"
            + "  --reader-danger:#b3261e;\n"
            + "  --reader-disabled:#77818d;\n"
            + "  --reader-radius:16px;\n"
            + "  --reader-radius-small:8px;\n"
            + "  --reader-font:sans-serif;\n"
            + "  --reader-body-size:14px;\n"
            + "  --reader-title-size:20px;\n"
            + "  --reader-label-size:12px;\n"
            + "}\n"
            + "*,*::before,*::after{box-sizing:border-box;}\n"
            + "html,body{margin:0;padding:0;background:var(--reader-bg);color:var(--reader-ink);\n"
            + "  font-family:var(--reader-font);font-size:var(--reader-body-size);line-height:1.55;\n"
            + "  -webkit-text-size-adjust:100%;}\n"
            + "h1,h2,h3{margin:0 0 12px;color:var(--reader-ink);line-height:1.3;font-weight:600;}\n"
            + "h1{font-size:var(--reader-title-size);}\n"
            + "h2{font-size:17px;}\n"
            + "h3{font-size:15px;}\n"
            + "p{margin:0 0 12px;}\n"
            + "a{color:var(--reader-blue);text-decoration:none;}\n"
            + "button,input,select,textarea{font-family:inherit;font-size:inherit;}\n"
            + ".bcpp-card{background:var(--reader-card);border:1px solid var(--reader-line);\n"
            + "  border-radius:var(--reader-radius);padding:16px;}\n"
            + ".bcpp-muted{color:var(--reader-muted);}\n"
            + ".bcpp-label{color:var(--reader-muted);font-size:var(--reader-label-size);}\n"
            + ".bcpp-button{display:inline-flex;align-items:center;justify-content:center;\n"
            + "  min-height:48px;padding:0 18px;border:0;border-radius:var(--reader-radius-small);\n"
            + "  background:var(--reader-blue);color:#ffffff;font-weight:600;cursor:pointer;}\n"
            + ".bcpp-button[disabled]{background:var(--reader-disabled);cursor:default;}\n"
            + ".bcpp-input{width:100%;min-height:44px;padding:8px 12px;border:1px solid var(--reader-line);\n"
            + "  border-radius:var(--reader-radius-small);background:var(--reader-surface);\n"
            + "  color:var(--reader-ink);}\n"
            + ".bcpp-danger{color:var(--reader-danger);}\n";

    /** MIME type for one plugin asset path, chosen by its extension. */
    public static String mimeType(String path) {
        if (path == null) return "application/octet-stream";
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) return "application/octet-stream";
        String extension = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        if ("html".equals(extension) || "htm".equals(extension)) return "text/html";
        if ("css".equals(extension)) return "text/css";
        if ("js".equals(extension) || "mjs".equals(extension)) return "application/javascript";
        if ("json".equals(extension)) return "application/json";
        if ("svg".equals(extension)) return "image/svg+xml";
        if ("png".equals(extension)) return "image/png";
        if ("jpg".equals(extension) || "jpeg".equals(extension)) return "image/jpeg";
        if ("gif".equals(extension)) return "image/gif";
        if ("webp".equals(extension)) return "image/webp";
        if ("ico".equals(extension)) return "image/x-icon";
        if ("woff2".equals(extension)) return "font/woff2";
        if ("woff".equals(extension)) return "font/woff";
        if ("ttf".equals(extension)) return "font/ttf";
        if ("txt".equals(extension) || "md".equals(extension)) return "text/plain";
        return "application/octet-stream";
    }

    /** Character encoding for a response body, or {@code null} for binary payloads. */
    public static String encodingFor(String mime) {
        if (mime == null) return null;
        if (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json")
                || mime.contains("svg") || mime.contains("xml")) {
            return "UTF-8";
        }
        return null;
    }
}
