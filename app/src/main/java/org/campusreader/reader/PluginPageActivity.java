package org.campusreader.reader;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.campusreader.auth.ScreenPrivacy;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.host.InstalledPlugin;
import org.campusreader.plugin.host.PluginPageBridge;
import org.campusreader.plugin.host.PluginPrefs;
import org.campusreader.plugin.host.PluginRegistry;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

/**
 * Hosts one plugin-owned HTML page ({@code manifest.ui.pages}) inside the app. Each plugin gets an
 * isolated virtual origin {@code https://<plugin-id>.plugin.local/}; the WebView only loads
 * package assets served by {@link #intercept(Uri)} plus the built-in BCPP SDK/theme, so a page
 * cannot reach the network, app-private files or another plugin's data. The page talks to the
 * platform through the same permission-checked bridge QuickJS plugins use.
 */
public final class PluginPageActivity extends Activity {
    public static final String EXTRA_PROFILE = "profile";
    public static final String EXTRA_PLUGIN_ID = "pluginId";
    public static final String EXTRA_PAGE_ID = "pageId";

    private static final String HOST_SUFFIX = ".plugin.local";
    private static final String JS_INTERFACE = "CampusReaderPlugin";
    private static final Pattern REQUEST_ID = Pattern.compile("[0-9]{1,9}");

    private String profile;
    private InstalledPlugin plugin;
    private File assetsDir;
    private WebView web;
    private PluginPageBridge bridge;
    private ExecutorService worker;
    private volatile boolean originTrusted;
    private volatile boolean closed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScreenPrivacy.protect(getWindow());
        profile = getIntent().getStringExtra(EXTRA_PROFILE);
        if (profile == null || profile.isEmpty()) profile = "local";
        if (!AiProfile.owns(this, profile)) { finish(); return; }
        String pluginId = getIntent().getStringExtra(EXTRA_PLUGIN_ID);
        if (pluginId == null || pluginId.isEmpty()) { fail("插件页面缺少插件标识"); return; }
        InstalledPlugin found = PluginRegistry.find(this, pluginId);
        if (found == null) { fail("插件未安装或已损坏"); return; }
        if (found.manifest == null || found.manifest.name == null) { fail("插件清单不可用"); return; }
        if (!new PluginPrefs(this, profile).isEnabled(found.id)) { fail("插件未启用，请先在插件中心启用"); return; }
        List<PluginManifest.PageDecl> pages = found.manifest.ui == null ? null : found.manifest.ui.pages;
        if (pages == null || pages.isEmpty()) { fail("插件没有声明页面"); return; }
        String pageId = getIntent().getStringExtra(EXTRA_PAGE_ID);
        PluginManifest.PageDecl page = null;
        for (PluginManifest.PageDecl candidate : pages) {
            if (candidate == null || candidate.entry == null) continue;
            if (pageId == null || pageId.isEmpty() || pageId.equals(candidate.id)) { page = candidate; break; }
        }
        if (page == null) { fail("找不到插件页面"); return; }
        if (!page.entry.startsWith("assets/")) { fail("插件页面资源缺失"); return; }
        File entryFile = found.assetFile(page.entry);
        if (entryFile == null || !entryFile.isFile()) { fail("插件页面资源缺失"); return; }
        File dir = found.assetDir();
        if (!inside(dir, entryFile)) { fail("插件页面资源缺失"); return; }
        try {
            bridge = PluginPageBridge.open(this, profile, found);
        } catch (RuntimeException unavailable) {
            fail("插件页面桥不可用");
            return;
        }
        worker = Executors.newSingleThreadExecutor();
        plugin = found;
        assetsDir = dir;
        build(page);
    }

    @Override protected void onResume() {
        super.onResume();
        WebView view = web;
        if (view != null) view.onResume();
    }

    @Override protected void onPause() {
        WebView view = web;
        if (view != null) view.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        closed = true;
        originTrusted = false;
        PluginPageBridge activeBridge = bridge;
        bridge = null;
        if (activeBridge != null) {
            try { activeBridge.close(); } catch (RuntimeException ignored) { /* already gone */ }
        }
        ExecutorService executor = worker;
        worker = null;
        if (executor != null) executor.shutdownNow();
        WebView view = web;
        web = null;
        if (view != null) {
            try { view.removeJavascriptInterface(JS_INTERFACE); } catch (RuntimeException ignored) { }
            try { view.stopLoading(); } catch (RuntimeException ignored) { }
            try { view.loadUrl("about:blank"); } catch (RuntimeException ignored) { }
            ViewGroup parent = view.getParent() instanceof ViewGroup ? (ViewGroup) view.getParent() : null;
            if (parent != null) parent.removeView(view);
            try { view.destroy(); } catch (RuntimeException ignored) { }
        }
        super.onDestroy();
    }

    private void build(PluginManifest.PageDecl page) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ReaderUi.BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(ReaderUi.SURFACE);
        bar.setPadding(dp(4), dp(6), dp(16), dp(6));
        bar.addView(ReaderUi.iconButton(this, "back", "返回", new View.OnClickListener() {
            @Override public void onClick(View ignored) { finish(); }
        }), new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = ReaderUi.text(this, page.title, 20, ReaderUi.INK);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView pluginName = ReaderUi.text(this, plugin.manifest.name, 12, ReaderUi.MUTED);
        pluginName.setSingleLine(true);
        pluginName.setPadding(dp(8), 0, 0, 0);
        bar.addView(pluginName, new LinearLayout.LayoutParams(-2, -2));
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        View divider = new View(this);
        divider.setBackgroundColor(ReaderUi.LINE);
        root.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));

        web = new WebView(this);
        web.setBackgroundColor(ReaderUi.BG);
        web.setSaveEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) {
            web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setSaveFormData(false);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        // Package assets are served by the host and can change with an update; never serve a
        // stale copy from the WebView cache.
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setUserAgentString(ReaderHttp.USER_AGENT);
        web.addJavascriptInterface(new Bridge(), JS_INTERFACE);
        web.setWebViewClient(new PageClient());
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        web.loadUrl("https://" + plugin.id + HOST_SUFFIX + "/" + page.entry);
    }

    private final class PageClient extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return intercept(request == null ? null : request.getUrl());
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return navigate(request == null ? null : request.getUrl());
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return navigate(url == null ? null : Uri.parse(url));
        }

        @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
            originTrusted = isOrigin(url == null ? null : Uri.parse(url));
            super.onPageStarted(view, url, icon);
        }

        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            if (handler != null) handler.cancel();
        }
    }

    /** Serves the built-in SDK/theme and plugin package assets; everything else is a 404. */
    private WebResourceResponse intercept(Uri uri) {
        if (uri == null || !isOrigin(uri)) return notFound();
        originTrusted = true;
        String path = uri.getPath();
        if (path == null || path.isEmpty()) path = "/";
        if ("/__app__/bridge.js".equals(path)) {
            return textResponse("application/javascript", PluginPageAssets.BRIDGE_JS);
        }
        if ("/__app__/theme.css".equals(path)) {
            return textResponse("text/css", PluginPageAssets.THEME_CSS);
        }
        if (!path.startsWith("/assets/") || path.indexOf("..") >= 0 || path.indexOf('\\') >= 0) {
            return notFound();
        }
        File file = plugin == null ? null : plugin.assetFile(path.substring(1));
        if (file == null || !file.isFile() || !inside(assetsDir, file)) return notFound();
        String mime = PluginPageAssets.mimeType(file.getName());
        try {
            return new WebResourceResponse(mime, PluginPageAssets.encodingFor(mime), new FileInputStream(file));
        } catch (IOException unreadable) {
            return notFound();
        }
    }

    /** Same origin stays in the WebView; ordinary external links go to the system browser. */
    private boolean navigate(Uri uri) {
        if (uri == null) return true;
        if (isOrigin(uri)) {
            originTrusted = true;
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (ActivityNotFoundException noBrowser) {
                // No browser to hand the link to; the page keeps running where it is.
            }
        }
        // Block every other scheme (file/content/intent/javascript/...) instead of forwarding it.
        return true;
    }

    private boolean isOrigin(Uri uri) {
        if (uri == null || plugin == null) return false;
        if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
        String host = uri.getHost();
        if (host == null || !host.equalsIgnoreCase(plugin.id + HOST_SUFFIX)) return false;
        int port = uri.getPort();
        return port == -1 || port == 443;
    }

    private static boolean inside(File dir, File file) {
        if (dir == null || file == null) return false;
        try {
            String base = dir.getCanonicalPath();
            String path = file.getCanonicalPath();
            String prefix = base.endsWith(File.separator) ? base : base + File.separator;
            return path.startsWith(prefix);
        } catch (IOException broken) {
            return false;
        }
    }

    private static WebResourceResponse textResponse(String mime, String body) {
        return new WebResourceResponse(mime, "UTF-8",
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static WebResourceResponse notFound() {
        WebResourceResponse response = new WebResourceResponse("text/plain", "UTF-8",
                new ByteArrayInputStream(new byte[0]));
        response.setStatusCode(404);
        response.setReasonPhrase("Not Found");
        return response;
    }

    private final class Bridge {
        @JavascriptInterface public String context() {
            PluginPageBridge active = bridge;
            if (active == null || closed || !originTrusted) return "{}";
            return active.contextJson();
        }

        @JavascriptInterface public void call(String op, String argsJson, String requestId) {
            if (closed || !originTrusted) return;
            if (requestId == null || !REQUEST_ID.matcher(requestId).matches()) return;
            final String id = requestId;
            final String opName = op == null ? "" : op;
            ExecutorService executor = worker;
            if (executor == null) return;
            try {
                executor.execute(new Runnable() {
                    @Override public void run() { dispatch(opName, argsJson, id); }
                });
            } catch (RejectedExecutionException stopping) {
                // Activity is being destroyed; there is no page left to answer.
            }
        }
    }

    private void dispatch(String op, String argsJson, String requestId) {
        PluginPageBridge active = bridge;
        if (active == null || closed) return;
        String payload = active.call(op, argsJson);
        final String script = resolveScript(requestId, active.lastErrorCode(), payload);
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (closed) return;
                WebView view = web;
                if (view == null) return;
                try { view.evaluateJavascript(script, null); } catch (RuntimeException ignored) { }
            }
        });
    }

    private static String resolveScript(String requestId, String errorCode, String payload) {
        String id = JSONObject.quote(requestId == null ? "" : requestId);
        String code = errorCode == null ? "null" : JSONObject.quote(errorCode);
        String value;
        if (payload == null) {
            value = "null";
        } else {
            try {
                new JSONTokener(payload).nextValue();
                value = jsSafe(payload);
            } catch (Exception broken) {
                value = JSONObject.quote(payload);
            }
        }
        return "window.__bcppHostResolve(" + id + "," + value + "," + code + ")";
    }

    /** LINE/PARAGRAPH separators terminate JS source lines; JSON escapes keep the payload valid. */
    private static String jsSafe(String json) {
        return json.replace(String.valueOf((char) 0x2028), "\\u2028")
                .replace(String.valueOf((char) 0x2029), "\\u2029");
    }

    private int dp(int value) {
        return ReaderUi.dp(this, value);
    }

    private void fail(String message) {
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
        finish();
    }
}
