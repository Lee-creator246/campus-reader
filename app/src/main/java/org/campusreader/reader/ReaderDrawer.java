package org.campusreader.reader;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeQuery;
import org.campusreader.notices.NoticeTag;
import org.campusreader.portal.CampusPortalParser;
import java.util.List;
import java.util.concurrent.ExecutorService;

/** Navigation drawer presentation, async badge/tag loading, and connection status controls. */
final class ReaderDrawer {
    private static final int BLUE = ReaderUi.BLUE;
    private static final int INK = ReaderUi.INK;
    private static final int MUTED = ReaderUi.MUTED;

    interface Host {
        String profile();
        String source();
        String sourceTitle();
        int filter();
        boolean priorityOnly();
        boolean isDetailVisible();
        boolean isBusy();
        boolean isClearingSession();
        boolean isPortalVerified();
        String refreshingProfile();
        String refreshingSource();
        int generation();
        KeywordRules keywordRules();
        ReaderFilterState libraryFilter();
        SubscriptionManager subscriptions();
        String statusText();
        ExecutorService worker();
        void ui(int token, Runnable action);
        void hideKeyboard();
        void selectSource(String key, String title, int selectedFilter);
        void selectTag(NoticeTag tag);
        void showPriority();
        void openKeywordRules();
        void showSubscriptionMenu();
        void manageTags();
        void portalLogin();
        void checkCampusPortal();
        void connect();
        void refreshNow();
        void openSettings();
    }

    private final Activity activity;
    private final Host host;
    private DrawerLayout nativeDrawer;
    private ScrollView drawerScroll;
    private LinearLayout drawerPanel;
    private int drawerSequence;
    private TextView allCount;
    private TextView laterCount;
    private TextView priorityCount;
    private TextView status;
    private TextView connectionStatus;
    private TextView connectionHint;
    private Button portalButton;

    ReaderDrawer(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void attach(DrawerLayout drawerLayout, View drawerHost) {
        nativeDrawer = drawerLayout;
        if (drawerHost instanceof ScrollView) {
            drawerScroll = (ScrollView) drawerHost;
        } else {
            drawerScroll = new ScrollView(activity);
            ((ViewGroup) drawerHost).addView(drawerScroll);
        }
        drawerPanel = column();
        drawerPanel.setBackgroundColor(ReaderUi.SURFACE);
        drawerScroll.addView(drawerPanel);
        populate();
        nativeDrawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override public void onDrawerOpened(View view) {
                host.hideKeyboard();
                populate();
            }

            @Override public void onDrawerSlide(View view, float offset) {
                if (offset > 0) host.hideKeyboard();
            }
        });
    }

    boolean isAttached() {
        return nativeDrawer != null;
    }

    boolean isOpen() {
        return nativeDrawer != null && nativeDrawer.isDrawerOpen(GravityCompat.START);
    }

    void close() {
        if (nativeDrawer != null) nativeDrawer.closeDrawer(GravityCompat.START);
    }

    void toggle() {
        if (nativeDrawer != null && !host.isDetailVisible()) {
            host.hideKeyboard();
            if (isOpen()) close();
            else nativeDrawer.openDrawer(GravityCompat.START);
        }
    }

    void renderStatus() {
        if (status != null && !host.isDetailVisible()) status.setText(host.statusText());
    }

    void updateConnectionStatus() {
        if (connectionStatus == null) return;
        String profile = host.profile();
        boolean checking = host.isBusy()
                && profile.equals(host.refreshingProfile())
                && CampusPortalParser.SOURCE.equals(host.refreshingSource());
        boolean ready = PortalAccess.isReady(activity);
        connectionStatus.setText(PortalAccess.routeLabel(activity) + " · "
                + (checking ? "正在同步" : host.isPortalVerified() ? "门户已验证" : "门户待检查"));
        if (connectionHint != null) {
            long last = new ReaderPreferences(activity).getLastSuccessfulMillis(profile);
            connectionHint.setText("校内优先直连，校外按需连接 VPN"
                    + (last > 0
                            ? "\n上次完整同步：" + android.text.format.DateFormat.format("MM-dd HH:mm", last)
                            : "\n尚未完成一次同步"));
        }
        if (portalButton != null) {
            boolean enabled = !host.isBusy() && !host.isClearingSession();
            portalButton.setEnabled(enabled);
            portalButton.setAlpha(enabled ? 1f : .38f);
            portalButton.setText(ready ? "检查并刷新门户" : "登录 / 恢复连接");
            portalButton.setOnClickListener(v -> {
                close();
                if (ready) host.checkCampusPortal();
                else host.connect();
            });
        }
    }

    void populate() {
        if (drawerPanel == null || host.isDetailVisible()) return;
        final int drawerRequest = ++drawerSequence;
        final String profile = host.profile();
        final String source = host.source();
        final String sourceTitle = host.sourceTitle();
        final int filter = host.filter();
        final boolean priorityOnly = host.priorityOnly();
        final ReaderFilterState libraryFilter = host.libraryFilter();

        drawerPanel.removeAllViews();
        View header = activity.getLayoutInflater().inflate(R.layout.reader_list_header, drawerPanel, false);
        ((TextView) header.findViewById(R.id.reader_user_name)).setText("北邮人信息");
        ((TextView) header.findViewById(R.id.reader_user_email)).setText("与你有关的校园信息");
        ((ImageView) header.findViewById(R.id.reader_user_image)).setImageDrawable(ReaderUi.icon(activity, "book", BLUE));
        header.findViewById(R.id.reader_image_drop).setVisibility(View.GONE);
        drawerPanel.addView(header);

        allCount = item(drawerPanel, "book", "全部校内通知",
                CampusPortalParser.SOURCE.equals(source) && filter == 0 && !priorityOnly
                        && libraryFilter.tags.isEmpty() && sourceTitle.equals("全部校内通知"),
                () -> host.selectSource(CampusPortalParser.SOURCE, "全部校内通知", 0));
        laterCount = item(drawerPanel, "star", "稍后读", filter == 2 && !priorityOnly,
                () -> host.selectSource(CampusPortalParser.SOURCE, "稍后读", 2));
        priorityCount = item(drawerPanel, "eye", "重点关注", priorityOnly, host::showPriority);
        item(drawerPanel, "settings", "关键词规则", false, host::openKeywordRules);
        item(drawerPanel, "refresh", "刷新与提醒记录", false,
                () -> activity.startActivity(new Intent(activity, NotificationHistoryActivity.class)
                        .putExtra(NotificationHistoryActivity.EXTRA_PROFILE, profile)));
        item(drawerPanel, "summary", "AI 摘要服务", false,
                () -> activity.startActivity(new Intent(activity, AiSettingsActivity.class)
                        .putExtra(AiSettingsActivity.EXTRA_PROFILE, profile)));
        item(drawerPanel, "book", "政策资料库", false,
                () -> activity.startActivity(new Intent(activity, PolicyLibraryActivity.class)
                        .putExtra("profile", profile)));

        section(drawerPanel, "订阅");
        item(drawerPanel, "feed", "校内通知",
                CampusPortalParser.SOURCE.equals(source) && filter != 2 && !priorityOnly
                        && libraryFilter.tags.isEmpty() && !sourceTitle.equals("全部校内通知"),
                () -> host.selectSource(CampusPortalParser.SOURCE, "校内通知", 0));
        for (SubscriptionManager.Subscription subItem : host.subscriptions().list()) {
            item(drawerPanel, "feed", subItem.title, RssParser.source(subItem.url).equals(source),
                    () -> host.selectSource(RssParser.source(subItem.url), subItem.title, 0));
        }
        item(drawerPanel, "link", "添加 / 管理订阅", false, host::showSubscriptionMenu);

        section(drawerPanel, "标签");
        LinearLayout tagsPanel = column();
        drawerPanel.addView(tagsPanel);
        item(drawerPanel, "tag", "管理标签", false, host::manageTags);

        section(drawerPanel, "校园访问");
        connectionStatus = text("", 12, MUTED);
        connectionStatus.setPadding(dp(16), 0, dp(16), dp(8));
        drawerPanel.addView(connectionStatus);
        connectionHint = text("", 12, MUTED);
        connectionHint.setPadding(dp(16), 0, dp(16), dp(8));
        drawerPanel.addView(connectionHint);
        item(drawerPanel, "settings", "关注偏好", false,
                () -> activity.startActivity(new Intent(activity, InterestsActivity.class)
                        .putExtra(InterestsActivity.EXTRA_PROFILE, profile)));
        item(drawerPanel, "eye", "体验反馈", false,
                () -> activity.startActivity(new Intent(activity, SurveyActivity.class)
                        .putExtra(SurveyActivity.EXTRA_PROFILE, profile)));
        item(drawerPanel, "link", "账号与校园连接", false,
                () -> activity.startActivity(new Intent(activity, LoginActivity.class)
                        .putExtra(LoginActivity.EXTRA_MANAGE, true)));
        portalButton = button("检查 / 登录信息门户", v -> {
            close();
            host.portalLogin();
        });
        portalButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        portalButton.setPadding(dp(56), 0, dp(16), 0);
        drawerPanel.addView(portalButton, new LinearLayout.LayoutParams(-1, dp(48)));
        item(drawerPanel, "refresh", "刷新通知", false, host::refreshNow);
        status = text(host.statusText(), 12, MUTED);
        status.setPadding(dp(16), dp(4), dp(16), dp(12));
        drawerPanel.addView(status);

        View separator = new View(activity);
        separator.setBackgroundColor(ReaderUi.LINE);
        drawerPanel.addView(separator, new LinearLayout.LayoutParams(-1, dp(1)));
        item(drawerPanel, "download", "下载文件", false, () -> MediaActions.viewDownloads(activity));
        View settingsRow = activity.getLayoutInflater().inflate(R.layout.reader_list_footer, drawerPanel, false);
        ((TextView) settingsRow.findViewById(R.id.reader_text_settings)).setText("设置");
        settingsRow.findViewById(R.id.reader_ll_settings).setOnClickListener(v -> {
            close();
            host.openSettings();
        });
        drawerPanel.addView(settingsRow);

        final int token = host.generation();
        final LinearLayout current = drawerPanel;
        final KeywordRules rules = host.keywordRules();
        host.worker().execute(() -> {
            try (CampusNoticeStore store = new CampusNoticeStore(activity, profile)) {
                List<NoticeTag> tags = store.listTags();
                long unread = store.count(rules.apply(
                        NoticeQuery.builder(CampusPortalParser.SOURCE).unreadOnly(true), false).build());
                long saved = store.count(rules.apply(
                        NoticeQuery.builder(CampusPortalParser.SOURCE).laterOnly(true), false).build());
                long focused = focusedCount(store, rules, profile);
                host.ui(token, () -> {
                    if (drawerPanel != current || host.isDetailVisible() || drawerRequest != drawerSequence) return;
                    allCount.setText(unread == 0 ? "" : Long.toString(unread));
                    laterCount.setText(saved == 0 ? "" : Long.toString(saved));
                    priorityCount.setText(focused == 0 ? "" : Long.toString(focused));
                    for (NoticeTag tag : tags) {
                        item(tagsPanel, "tag", tag.name, host.libraryFilter().tags.contains(tag.id),
                                () -> host.selectTag(tag));
                    }
                });
            } catch (Exception ignored) {}
        });
        updateConnectionStatus();
    }

    private void section(LinearLayout panel, String value) {
        TextView label = text(value, 12, MUTED);
        label.setPadding(dp(16), dp(20), dp(16), dp(8));
        panel.addView(label);
    }

    private TextView item(LinearLayout panel, String image, String value, boolean selected, Runnable action) {
        View row = activity.getLayoutInflater().inflate(R.layout.reader_item_list_group, panel, false);
        ImageView symbol = row.findViewById(R.id.reader_image);
        symbol.setImageDrawable(ReaderUi.icon(activity, image, selected ? BLUE : MUTED));
        TextView label = row.findViewById(R.id.reader_text);
        label.setText(value);
        label.setTextColor(selected ? BLUE : INK);
        TextView count = row.findViewById(R.id.reader_textCount);
        count.setText("");
        row.findViewById(R.id.reader_ll_selected).setBackgroundColor(BLUE);
        row.findViewById(R.id.reader_ll_selected).setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
        ReaderUi.selectable(row, selected ? ReaderUi.TINT : ReaderUi.SURFACE);
        row.setContentDescription(value);
        row.setOnClickListener(v -> {
            close();
            action.run();
        });
        panel.addView(row);
        return count;
    }

    private long focusedCount(CampusNoticeStore store, KeywordRules rules, String owner) {
        long count = 0;
        for (CachedNotice notice : store.query(rules.apply(
                NoticeQuery.builder(CampusPortalParser.SOURCE).unreadOnly(true).page(1000, 0), false).build())) {
            if (!RecommendationEngine.priorityReason(activity, owner, notice, rules).isEmpty()) count++;
        }
        return count;
    }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.VERTICAL);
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
