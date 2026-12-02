package org.campusreader.reader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.portal.CampusPortalParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;

/** Notice detail WebView, bottom action bar, attachments/images, text zoom, and body refetch. */
final class ReaderDetailView {
    private static final int BLUE = ReaderUi.BLUE;
    private static final int INK = ReaderUi.INK;
    private static final int MUTED = ReaderUi.MUTED;

    interface Host {
        SharedPreferences preferences();
        String profile();
        String sourceTitle();
        int generation();
        long foregroundRequestGeneration();
        boolean isDetailVisible();
        CampusPortalParser parser();
        SubscriptionManager subscriptions();
        ExecutorService network();
        void ui(int token, Runnable action);
        void onWillShowDetail();
        void showList();
        void loadCache();
        void setFlag(NoticeKey key, boolean read, boolean value, Runnable after);
        void editTags(NoticeKey key);
        void connect();
        byte[] imageData(String profile, String url) throws IOException;
    }

    private final Activity activity;
    private final Host host;
    private WebView detailWeb;

    ReaderDetailView(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void show(CachedNotice cached) {
        show(cached, cached.bodyCached ? cached.content : null);
    }

    void show(CachedNotice cached, CampusNotice displayed) {
        host.onWillShowDetail();
        final CampusNotice notice = displayed == null ? cached.content : displayed;
        final String p = host.profile();
        final int token = host.generation();
        final boolean hasBody = displayed != null && !displayed.bodyHtml.trim().isEmpty();
        final boolean[] flags = {cached.read, cached.later};
        final boolean[] opened = {false};

        LinearLayout root = column();
        root.setBackgroundColor(ReaderUi.SURFACE);
        LinearLayout top = row();
        top.addView(icon("close", "返回通知列表", v -> host.showList()), new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView sourceName = text(
                CampusPortalParser.SOURCE.equals(notice.key.source) ? "校内通知" : host.sourceTitle(), 13, MUTED);
        sourceName.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(sourceName, new LinearLayout.LayoutParams(0, dp(48), 1));
        root.addView(top);
        root.addView(new ReaderSummaryPanel(activity, AiSummaryPresentation.view(activity, p, notice.key)),
                new LinearLayout.LayoutParams(-1, -2));

        View bar = activity.getLayoutInflater().inflate(R.layout.reader_reader_bottom_bar, root, false);
        Button unread = bar.findViewById(R.id.reader_btn_read);
        Button later = bar.findViewById(R.id.reader_btn_star);
        updateButtons(unread, later, flags);
        unread.setOnClickListener(v -> {
            opened[0] = true;
            flags[0] = !flags[0];
            updateButtons(unread, later, flags);
            host.setFlag(notice.key, true, flags[0], null);
        });
        later.setOnClickListener(v -> {
            flags[1] = !flags[1];
            updateButtons(unread, later, flags);
            host.setFlag(notice.key, false, flags[1], null);
        });
        bar.findViewById(R.id.reader_btn_tag).setOnClickListener(v -> host.editTags(notice.key));
        bar.findViewById(R.id.reader_btn_share).setOnClickListener(v -> shareNotice(notice));
        bar.findViewById(R.id.reader_btn_more).setOnClickListener(v -> showArticleMenu(cached, notice));
        Button summary = bar.findViewById(R.id.reader_btn_summary);
        summary.setCompoundDrawablesWithIntrinsicBounds(null, ReaderUi.icon(activity, "summary", INK), null, null);
        summary.setOnClickListener(v -> openSummary(notice.key));
        ((Button) bar.findViewById(R.id.reader_btn_tag))
                .setCompoundDrawablesWithIntrinsicBounds(null, ReaderUi.icon(activity, "tag", INK), null, null);
        ((Button) bar.findViewById(R.id.reader_btn_more))
                .setCompoundDrawablesWithIntrinsicBounds(null, ReaderUi.icon(activity, "more", INK), null, null);

        if (!hasBody) {
            root.addView(button("正文已清理 · 联网重新获取", v -> refetchBody(cached)),
                    new LinearLayout.LayoutParams(-1, dp(48)));
        }

        detailWeb = new WebView(activity);
        detailWeb.setBackgroundColor(ReaderUi.SURFACE);
        WebSettings settings = detailWeb.getSettings();
        settings.setJavaScriptEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setDomStorageEnabled(false);
        settings.setTextZoom(host.preferences().getInt("reader-text-zoom", 100));
        detailWeb.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                openArticleLink(notice, p, url);
                return true;
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                openArticleLink(notice, p, request.getUrl().toString());
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (!notice.imageUrls.contains(url)) {
                    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }
                try {
                    byte[] data = host.imageData(p, url);
                    return new WebResourceResponse("image/*", null, new ByteArrayInputStream(data));
                } catch (Exception e) {
                    return new WebResourceResponse("image/png", null, new ByteArrayInputStream(new byte[0]));
                }
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (hasBody && !opened[0] && view == detailWeb && token == host.generation()
                        && p.equals(host.profile())) {
                    opened[0] = true;
                    flags[0] = true;
                    updateButtons(unread, later, flags);
                    host.setFlag(notice.key, true, true, null);
                }
            }
        });
        detailWeb.setOnLongClickListener(v -> {
            WebView.HitTestResult hit = detailWeb.getHitTestResult();
            if (hit != null && (hit.getType() == WebView.HitTestResult.IMAGE_TYPE
                    || hit.getType() == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)) {
                int index = notice.imageUrls.indexOf(hit.getExtra());
                if (index >= 0) {
                    MediaActions.showImages(activity, p, notice.imageUrls, index);
                    return true;
                }
            }
            return false;
        });

        root.addView(detailWeb, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(bar);
        activity.setContentView(root);

        String attachments = "";
        if (!notice.attachments.isEmpty()) {
            StringBuilder links = new StringBuilder("<section class='attachments'><h2>附件</h2>");
            for (CampusNotice.Attachment a : notice.attachments) {
                links.append("<p><a href='").append(ReaderActivity.escape(a.url))
                        .append("'>").append(ReaderActivity.escape(a.name)).append("</a></p>");
            }
            attachments = links.append("</section>").toString();
        }
        String html = "<!doctype html><html><head><meta name='viewport' content='width=device-width, initial-scale=1'><meta charset='UTF-8'><style>"
                + "body{font:17px/1.7 sans-serif;color:#222;margin:0;padding:16px;overflow-wrap:anywhere}"
                + "h1{font-size:24px;line-height:1.4;font-weight:600;margin:8px 0 12px}"
                + "h2{font-size:17px}a{color:#2670c3}img{max-width:100%;height:auto}"
                + "table{max-width:100%;display:block;overflow-x:auto}iframe{display:none}"
                + ".date{font-size:12px;color:#888}.attachments{margin-top:24px;border-top:1px solid #eee}"
                + "</style></head><body><h1>" + ReaderActivity.escape(notice.title)
                + "</h1><p class='date'>" + ReaderActivity.date(notice.publishedAtMillis) + " · "
                + (CampusPortalParser.SOURCE.equals(notice.key.source) ? "校内通知" : ReaderActivity.escape(host.sourceTitle()))
                + "</p>"
                + (hasBody ? notice.bodyHtml : "<p>正文已按缓存规则清理。阅读状态、标签和原文地址仍保留。</p>")
                + attachments + "</body></html>";
        detailWeb.loadDataWithBaseURL(notice.originalUrl, html, "text/html", "UTF-8", null);
    }

    void destroy() {
        if (detailWeb != null) {
            detailWeb.destroy();
            detailWeb = null;
        }
    }

    private void updateButtons(Button read, Button later, boolean[] flags) {
        read.setText(flags[0] ? "未读" : "已读");
        read.setContentDescription(flags[0] ? "标为未读" : "标为已读");
        read.setTextColor(INK);
        read.setCompoundDrawablesWithIntrinsicBounds(
                null, ReaderUi.icon(activity, flags[0] ? "article_read" : "article_unread", INK), null, null);
        later.setText("稍后读");
        later.setContentDescription(flags[1] ? "取消稍后读" : "稍后读");
        later.setTextColor(flags[1] ? BLUE : INK);
        later.setCompoundDrawablesWithIntrinsicBounds(
                null, ReaderUi.icon(activity, flags[1] ? "article_star_filled" : "article_star", flags[1] ? BLUE : INK), null, null);
    }

    private void shareNotice(CampusNotice notice) {
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_SUBJECT, notice.title);
        share.putExtra(Intent.EXTRA_TEXT, notice.title + "\n" + notice.originalUrl);
        activity.startActivity(Intent.createChooser(share, "分享文章"));
    }

    private void openSummary(NoticeKey key) {
        activity.startActivity(new Intent(activity, AiSummaryActivity.class)
                .putExtra(AiSummaryActivity.EXTRA_PROFILE, host.profile())
                .putExtra(AiSummaryActivity.EXTRA_SOURCE, key.source)
                .putExtra(AiSummaryActivity.EXTRA_STABLE_ID, key.stableId));
    }

    private void showArticleMenu(CachedNotice cached, CampusNotice notice) {
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        names.add("打开原文");
        actions.add(() -> openExternal(notice.originalUrl));
        names.add("正文字号");
        actions.add(this::showTextSize);
        names.add("AI 摘要");
        actions.add(() -> openSummary(notice.key));
        names.add("分享通知");
        actions.add(() -> shareNotice(notice));
        if (!notice.imageUrls.isEmpty()) {
            names.add("查看图片（" + notice.imageUrls.size() + "）");
            actions.add(() -> MediaActions.showImages(activity, host.profile(), notice.imageUrls, 0));
        }
        if (!notice.attachments.isEmpty()) {
            names.add("附件（" + notice.attachments.size() + "）");
            actions.add(() -> showAttachments(notice));
        }
        if (!cached.bodyCached) {
            names.add("重新获取正文");
            actions.add(() -> refetchBody(cached));
        }
        new AlertDialog.Builder(activity)
                .setItems(names.toArray(new String[0]), (d, index) -> actions.get(index).run())
                .setNegativeButton("返回", null)
                .show();
    }

    private void showAttachments(CampusNotice notice) {
        String[] names = new String[notice.attachments.size()];
        for (int i = 0; i < names.length; i++) names[i] = notice.attachments.get(i).name;
        new AlertDialog.Builder(activity)
                .setTitle("附件")
                .setItems(names, (d, index) -> openArticleLink(notice, host.profile(), notice.attachments.get(index).url))
                .setNegativeButton("返回", null)
                .show();
    }

    private void openArticleLink(CampusNotice notice, String owner, String url) {
        for (CampusNotice.Attachment a : notice.attachments) {
            if (a.url.equals(url)) {
                if (ReaderHttp.isCampus(a.url)) {
                    MediaActions.downloadAttachment(activity, owner, a.url, a.name, notice.originalUrl);
                } else {
                    openExternal(a.url);
                }
                return;
            }
        }
        openExternal(url);
    }

    private void showTextSize() {
        int[] sizes = {90, 100, 110, 125, 140};
        String[] names = {"较小 · 90%", "标准 · 100%", "较大 · 110%", "大 · 125%", "特大 · 140%"};
        int selected = 1;
        int current = host.preferences().getInt("reader-text-zoom", 100);
        for (int i = 0; i < sizes.length; i++) {
            if (current == sizes[i]) selected = i;
        }
        new AlertDialog.Builder(activity)
                .setTitle("正文字号")
                .setSingleChoiceItems(names, selected, (dialog, index) -> {
                    host.preferences().edit().putInt("reader-text-zoom", sizes[index]).apply();
                    if (detailWeb != null) detailWeb.getSettings().setTextZoom(sizes[index]);
                    dialog.dismiss();
                })
                .setNegativeButton("返回", null)
                .show();
    }

    private void refetchBody(CachedNotice cached) {
        final WebView requestedPage = detailWeb;
        final String p = host.profile();
        final int token = host.generation();
        final boolean campus = CampusPortalParser.SOURCE.equals(cached.content.key.source);
        final SubscriptionManager.Subscription feed = host.subscriptions().find(cached.content.key.source);
        if (campus && !PortalAccess.isReady(activity)) {
            host.connect();
            return;
        }
        final ReaderPreferences requestPrefs = new ReaderPreferences(activity);
        final long portalGeneration = requestPrefs.getPortalGeneration();
        final long foregroundGeneration = host.foregroundRequestGeneration();
        final BooleanSupplier cancelled = () -> token != host.generation()
                || foregroundGeneration != host.foregroundRequestGeneration()
                || (campus && portalGeneration != requestPrefs.getPortalGeneration());
        Toast.makeText(activity, "正在重新获取正文…", Toast.LENGTH_SHORT).show();
        host.network().execute(() -> {
            SyncGate.Lease lease = campus ? SyncGate.tryAcquire(p) : null;
            if (campus && lease == null) {
                host.ui(token, () -> Toast.makeText(
                        activity, "正在刷新或认证，请稍后重新获取正文。", Toast.LENGTH_SHORT).show());
                return;
            }
            try (SyncGate.Lease ignored = lease; CampusNoticeStore store = new CampusNoticeStore(activity, p)) {
                ReaderHttp.RequestGuard guard = new ReaderHttp.RequestGuard(p, campus, Thread.currentThread(), cancelled);
                guard.check();
                CampusNotice notice = null;
                if (campus) {
                    ReaderHttp.Response response = ReaderHttp.get(
                            cached.content.originalUrl, 5 * 1024 * 1024, true, cancelled);
                    guard.check();
                    notice = host.parser().parseDetail(response.url, response.status, response.text()).notice;
                } else if (feed != null) {
                    notice = host.subscriptions().refetchNotice(feed, cached.content.key, cancelled);
                }
                if (notice == null || !notice.key.equals(cached.content.key)) throw new IOException();
                guard.check();
                store.upsert(Collections.singletonList(notice), System.currentTimeMillis());
                CachedNotice state = store.find(notice.key);
                CampusNotice body = notice;
                host.ui(token, () -> {
                    if (cancelled.getAsBoolean()) return;
                    if (!host.isDetailVisible() || detailWeb != requestedPage) {
                        if (!host.isDetailVisible()) host.loadCache();
                        return;
                    }
                    destroy();
                    show(state, body);
                });
            } catch (Exception e) {
                if (!cancelled.getAsBoolean()) {
                    host.ui(token, () -> Toast.makeText(
                            activity, "正文未能取回；请检查校园/门户登录，或打开原文。阅读状态未更改。", Toast.LENGTH_LONG).show());
                }
            }
        });
    }

    private void openExternal(String url) {
        try {
            URI uri = new URI(url);
            if (uri.getHost() == null || uri.getUserInfo() != null
                    || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                throw new IOException();
            }
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(activity, "无法打开链接；校园原文及附件需要有效校园连接。", Toast.LENGTH_LONG).show();
        }
    }

    private ImageButton icon(String name, String description, View.OnClickListener listener) {
        return ReaderUi.iconButton(activity, name, description, listener);
    }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private LinearLayout row() {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    private Button button(String value, View.OnClickListener click) {
        Button b = new Button(activity);
        b.setText(value);
        b.setTextSize(14);
        b.setTextColor(BLUE);
        b.setAllCaps(false);
        b.setMinWidth(dp(48));
        b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(8), 0, dp(8), 0);
        ReaderUi.selectable(b);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
