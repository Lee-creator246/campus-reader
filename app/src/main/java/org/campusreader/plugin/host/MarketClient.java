package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.plugin.PluginContract;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Read-only client for a static plugin market: one JSON index plus plugin package downloads.
 * The client never sends cookies or credentials, refuses plain HTTP and portal hosts, follows at
 * most five redirects (each re-checked as HTTPS), and caps both the index and package sizes.
 */
public final class MarketClient {
    public static final String INDEX_FORMAT = "bcpp.market.index";
    public static final int INDEX_VERSION = 1;
    private static final long MAX_INDEX_BYTES = 512 * 1024;
    private static final long MAX_PACKAGE_BYTES = 8L * 1024 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final int ATTEMPTS = 3;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build();

    private final String indexUrl;
    private final String label;

    public MarketClient(String indexUrl, String label) {
        this.indexUrl = indexUrl;
        this.label = label == null || label.isEmpty() ? "市场" : label;
    }

    public String indexUrl() { return indexUrl; }

    public String label() { return label; }

    /** One plugin listing from the index. */
    public static final class Entry {
        public final String id;
        public final String name;
        public final String description;
        public final String author;
        public final String version;
        public final String downloadUrl;
        public final String sha256;
        public final String trust;
        public final String changelog;
        public final String homepage;
        public final String category;
        public final boolean revoked;

        Entry(JSONObject json) {
            this.id = opt(json, "id");
            this.name = opt(json, "name");
            this.description = opt(json, "description");
            this.author = authorName(json);
            this.version = opt(json, "version");
            // Canonical key is "downloadUrl" (matches published bcpp.market.index v1);
            // "download" stays as a legacy alias for older third-party indexes.
            String url = opt(json, "downloadUrl");
            if (url.isEmpty()) url = opt(json, "download");
            this.downloadUrl = url;
            this.sha256 = opt(json, "sha256").toLowerCase(java.util.Locale.ROOT);
            this.trust = opt(json, "trust");
            this.changelog = opt(json, "changelog");
            this.homepage = opt(json, "homepage");
            this.category = opt(json, "category");
            this.revoked = json.optBoolean("revoked", false);
        }

        /** Indexes may declare author as a string or as {name, fingerprint}; display the name. */
        private static String authorName(JSONObject json) {
            Object value = json.opt("author");
            if (value instanceof JSONObject) return ((JSONObject) value).optString("name", "").trim();
            return value instanceof String ? ((String) value).trim() : "";
        }

        /** True when the listing is structurally usable as an install source. */
        public boolean installable() {
            return !revoked && !id.isEmpty() && !downloadUrl.isEmpty() && !version.isEmpty();
        }

        public String trustLabel() {
            if ("official".equals(trust)) return InstalledPlugin.Trust.OFFICIAL.label;
            if ("community".equals(trust)) return InstalledPlugin.Trust.COMMUNITY.label;
            return InstalledPlugin.Trust.UNVERIFIED.label;
        }
    }

    /** Parses an index document; unknown keys are ignored so the format can grow. */
    public static List<Entry> parseIndex(String body) throws IOException {
        JSONObject root;
        try {
            root = new JSONObject(body);
        } catch (Exception malformed) {
            throw new IOException("索引不是合法 JSON");
        }
        if (!INDEX_FORMAT.equals(root.optString("format", ""))) {
            throw new IOException("索引格式不受支持");
        }
        JSONArray plugins = root.optJSONArray("plugins");
        List<Entry> entries = new ArrayList<Entry>();
        if (plugins == null) return entries;
        for (int i = 0; i < plugins.length(); i++) {
            JSONObject item = plugins.optJSONObject(i);
            if (item != null) entries.add(new Entry(item));
        }
        return entries;
    }

    /** Fetches and parses the index; retries transient failures. */
    public List<Entry> fetchIndex() throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                return parseIndex(new String(get(indexUrl, MAX_INDEX_BYTES).bytes, java.nio.charset.StandardCharsets.UTF_8));
            } catch (IOException failure) {
                last = failure;
            }
        }
        throw last == null ? new IOException("索引不可用") : last;
    }

    /** Downloads a package to the given file, verifying the declared SHA-256 when present. */
    public void download(Context context, Entry entry, File target, Progress progress) throws IOException {
        if (entry.revoked) throw new IOException("该插件已下架");
        Downloaded downloaded = get(entry.downloadUrl, MAX_PACKAGE_BYTES);
        if (!entry.sha256.isEmpty()) {
            String actual = PluginPackage.sha256Hex(downloaded.bytes);
            if (!actual.equals(entry.sha256)) {
                throw new IOException("下载内容校验失败(SHA-256 不符)");
            }
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建下载目录");
        }
        FileOutputStream out = new FileOutputStream(target);
        try {
            out.write(downloaded.bytes);
        } finally {
            out.close();
        }
        if (progress != null) progress.onProgress(downloaded.bytes.length, downloaded.bytes.length);
    }

    /** Progress callback, invoked on the calling thread. */
    public interface Progress { void onProgress(long bytes, long total); }

    private static final class Downloaded {
        final byte[] bytes;
        final String url;
        Downloaded(byte[] bytes, String url) { this.bytes = bytes; this.url = url; }
    }

    private Downloaded get(String address, long limit) throws IOException {
        String url = address == null ? "" : address.trim();
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            requireAllowed(url);
            Request request = new Request.Builder().url(url).get().build();
            Response response;
            try {
                response = client.newCall(request).execute();
            } catch (IOException failure) {
                throw new IOException("网络不可用");
            }
            try {
                int code = response.code();
                if (code >= 300 && code < 400) {
                    String location = response.header("Location");
                    if (location == null || location.isEmpty()) throw new IOException("重定向缺少地址");
                    url = absolute(url, location);
                    continue;
                }
                if (code != 200) throw new IOException("服务器返回 " + code);
                ResponseBody body = response.body();
                if (body == null) throw new IOException("响应为空");
                byte[] bytes = body.bytes();
                if (bytes.length > limit) throw new IOException("响应超出大小限制");
                return new Downloaded(bytes, url);
            } finally {
                response.close();
            }
        }
        throw new IOException("重定向次数过多");
    }

    private static String absolute(String base, String location) throws IOException {
        if (location.startsWith("https://") || location.startsWith("http://")) return location;
        try {
            java.net.URI resolved = java.net.URI.create(base).resolve(location);
            return resolved.toString();
        } catch (RuntimeException malformed) {
            throw new IOException("重定向地址无效");
        }
    }

    private static void requireAllowed(String url) throws IOException {
        if (!PluginContract.isValidHttpsUrl(url)) throw new IOException("仅支持 HTTPS 地址");
        String host;
        try {
            host = java.net.URI.create(url).getHost();
        } catch (RuntimeException malformed) {
            throw new IOException("地址无效");
        }
        if (host == null) throw new IOException("地址无效");
        if (PluginContract.isBlacklistedHost(host)) throw new IOException("不能访问校园门户域名");
    }

    private static String opt(JSONObject json, String key) {
        String value = json.optString(key, "");
        return value == null ? "" : value.trim();
    }
}
