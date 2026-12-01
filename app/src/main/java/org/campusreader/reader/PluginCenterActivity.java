package org.campusreader.reader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;

import org.campusreader.auth.ScreenPrivacy;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.plugin.PluginContract;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginPermission;
import org.campusreader.plugin.host.InstalledPlugin;
import org.campusreader.plugin.host.MarketClient;
import org.campusreader.plugin.host.PluginHost;
import org.campusreader.plugin.host.PluginInstaller;
import org.campusreader.plugin.host.PluginLogStore;
import org.campusreader.plugin.host.PluginPackage;
import org.campusreader.plugin.host.PluginPrefs;
import org.campusreader.plugin.host.PluginRegistry;
import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Plugin center: discover plugins from static market indexes, install/update/rollback/uninstall,
 * enable or disable them, inspect permissions and run logs, edit declared settings, and import or
 * share {@code .bplugin} packages. Normal users never need to know about QuickJS or BCPP; those
 * details stay behind this screen.
 *
 * <p>Presentation follows the task-manager look the project converges on (list rows grouped in
 * soft white cards on a light gray page, tinted monogram tiles, quiet hairline dividers, one accent
 * color, one floating primary action) plus the platform rules in
 * {@code impeccable/skill/reference/android.md}: fixed top app bar, 48 dp touch targets, role-based
 * type sizes in sp, transient feedback in a snackbar, and progressive disclosure for the
 * trust/permission explanations.
 */
public final class PluginCenterActivity extends Activity {
    public static final String EXTRA_PROFILE = "profile";
    private static final int PICK_PACKAGE = 741;
    private static final int CREATE_EXPORT = 742;
    private static final String DEFAULT_INDEX =
            "https://cdn.jsdelivr.net/gh/Lee-creator246/campus-reader-market@main/index.json";
    private static final String PREFS = "plugin-market";

    // Type roles (Material scale, sp) at the reader's native density.
    private static final int SP_TITLE = 20;
    private static final int SP_ROW = 15;
    private static final int SP_BODY = 14;
    private static final int SP_LABEL = 12;
    private static final int SP_TINY = 11;

    private static final int TINT_BLUE = 0x14245bc4;
    private static final int TINT_GRAY = 0x0f19232d;
    private static final int TINT_DANGER = 0x1fb3261e;
    private static final int TINT_GREEN = 0x1f2e7d32;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private String profile;
    private String tab = "discover";
    private FrameLayout root;
    private LinearLayout content;
    private TextView tabDiscover;
    private TextView tabInstalled;
    private View discoverIndicator;
    private View installedIndicator;
    private androidx.swiperefreshlayout.widget.SwipeRefreshLayout swipe;
    private TextView snackBar;
    private Runnable snackDismiss;
    private List<MarketClient.Entry> entries = new ArrayList<MarketClient.Entry>();
    private String pendingExportPath;
    private AlertDialog menuDialog;
    private Future<?> task;
    private boolean busy;
    private String busyLabel = "";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScreenPrivacy.protect(getWindow());
        profile = getIntent().getStringExtra(EXTRA_PROFILE);
        if (profile == null || profile.isEmpty()) profile = "local";
        if (!AiProfile.owns(this, profile)) { finish(); return; }
        buildShell();
        render();
        handleIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override protected void onDestroy() {
        if (task != null) task.cancel(true);
        worker.shutdownNow();
        super.onDestroy();
    }

    private boolean active() { return !isFinishing() && !isDestroyed() && AiProfile.owns(this, profile); }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) uri = intent.getData();
        else if (Intent.ACTION_SEND.equals(intent.getAction())) uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (uri == null) return;
        setIntent(new Intent(this, PluginCenterActivity.class).putExtra(EXTRA_PROFILE, profile));
        importFrom(uri);
    }

    // --- shell ----------------------------------------------------------------

    private void buildShell() {
        root = new FrameLayout(this);
        root.setBackgroundColor(ReaderUi.BG);

        LinearLayout shell = column();
        root.addView(shell, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout bar = row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(6), dp(6), dp(2));
        ImageButton back = ReaderUi.iconButton(this, "back", "返回设置", new View.OnClickListener() {
            @Override public void onClick(View ignored) { finish(); }
        });
        bar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout titles = column();
        TextView title = ReaderUi.text(this, "插件中心", SP_TITLE, ReaderUi.INK);
        title.setTypeface(Typeface.create(ReaderUi.FONT, Typeface.BOLD));
        titles.addView(title);
        TextView subtitle = ReaderUi.text(this, "扩展信息源、摘要、筛选与日程", SP_LABEL, ReaderUi.MUTED);
        titles.addView(subtitle);
        bar.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        shell.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout tabRow = row();
        tabRow.setPadding(dp(16), dp(4), dp(16), 0);
        LinearLayout discoverTab = column();
        tabDiscover = tabLabel("发现");
        discoverIndicator = indicator(true);
        discoverTab.addView(tabDiscover, new LinearLayout.LayoutParams(-1, -2));
        discoverTab.addView(discoverIndicator, new LinearLayout.LayoutParams(-1, dp(2)));
        discoverTab.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View ignored) { switchTab("discover"); }
        });
        tabRow.addView(discoverTab, new LinearLayout.LayoutParams(0, dp(46), 1f));
        LinearLayout installedTab = column();
        tabInstalled = tabLabel("已安装");
        installedIndicator = indicator(false);
        installedTab.addView(tabInstalled, new LinearLayout.LayoutParams(-1, -2));
        installedTab.addView(installedIndicator, new LinearLayout.LayoutParams(-1, dp(2)));
        installedTab.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View ignored) { switchTab("installed"); }
        });
        tabRow.addView(installedTab, new LinearLayout.LayoutParams(0, dp(46), 1f));
        shell.addView(tabRow, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = column();
        content.setPadding(dp(16), dp(18), dp(16), dp(24));
        scroll.addView(content, new LinearLayout.LayoutParams(-1, -2));
        swipe = new androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this);
        swipe.addView(scroll, new androidx.swiperefreshlayout.widget.SwipeRefreshLayout.LayoutParams(-1, -1));
        swipe.setOnRefreshListener(new androidx.swiperefreshlayout.widget.SwipeRefreshLayout.OnRefreshListener() {
            @Override public void onRefresh() { pullAction(); }
        });
        shell.addView(swipe, new LinearLayout.LayoutParams(-1, 0, 1f));

        snackBar = ReaderUi.text(this, "", SP_BODY, Color.WHITE);
        snackBar.setBackground(ReaderUi.background(ReaderUi.INK, 10, this));
        snackBar.setPadding(dp(16), dp(12), dp(16), dp(12));
        snackBar.setVisibility(View.GONE);
        snackBar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams snackParams = new FrameLayout.LayoutParams(-2, -2);
        snackParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        snackParams.setMargins(dp(16), 0, dp(16), dp(20));
        root.addView(snackBar, snackParams);

        setContentView(root);
    }

    private void pullAction() {
        if (busy) { swipe.setRefreshing(false); return; }
        if ("discover".equals(tab)) refreshIndex(); else render();
    }

    private TextView tabLabel(String label) {
        TextView view = ReaderUi.text(this, label, SP_BODY, ReaderUi.MUTED);
        view.setGravity(Gravity.CENTER);
        view.setTypeface(Typeface.create(ReaderUi.FONT, Typeface.BOLD));
        return view;
    }

    private View indicator(boolean selected) {
        View view = new View(this);
        view.setBackgroundColor(selected ? ReaderUi.BLUE : Color.TRANSPARENT);
        return view;
    }

    private void switchTab(String value) {
        if (value.equals(tab)) return;
        tab = value;
        render();
    }

    private void updateChrome() {
        boolean discover = "discover".equals(tab);
        tabDiscover.setTextColor(discover ? ReaderUi.INK : ReaderUi.MUTED);
        tabInstalled.setTextColor(discover ? ReaderUi.MUTED : ReaderUi.INK);
        discoverIndicator.setBackgroundColor(discover ? ReaderUi.BLUE : Color.TRANSPARENT);
        installedIndicator.setBackgroundColor(discover ? Color.TRANSPARENT : ReaderUi.BLUE);
    }

    // --- render ---------------------------------------------------------------

    private void render() {
        updateChrome();
        if (swipe != null) swipe.setRefreshing(false);
        content.removeAllViews();
        if (busy) content.addView(busyCard());
        if ("installed".equals(tab)) renderInstalled(); else renderDiscover();
    }

    private void renderDiscover() {
        if (entries.isEmpty() && !busy) {
            content.addView(emptyState("grid", "还没有发现新插件",
                    "下拉刷新从市场索引获取插件，或导入本地的 .bplugin 文件。",
                    new LinearLayout.LayoutParams(-1, -2)));
            content.addView(utilityCard("发现", new Utility[]{
                    new Utility("refresh", "获取市场索引", new Runnable() {
                        @Override public void run() { refreshIndex(); }
                    }),
                    new Utility("link", "添加自定义索引", new Runnable() {
                        @Override public void run() { addIndexDialog(); }
                    }),
                    new Utility("download", "导入 .bplugin 文件", new Runnable() {
                        @Override public void run() { pickPackage(); }
                    }),
                    new Utility("eye", "信任等级说明", new Runnable() {
                        @Override public void run() { showTrustDialog(); }
                    })}));
            return;
        }

        LinearLayout market = card();
        market.addView(cardHeader("市场", entries.size() + " 个"));
        boolean first = true;
        for (MarketClient.Entry entry : entries) {
            addRow(market, entryRow(entry), first);
            first = false;
        }
        content.addView(market);

        content.addView(utilityCard("更多", new Utility[]{
                new Utility("refresh", "刷新市场索引", new Runnable() {
                    @Override public void run() { refreshIndex(); }
                }),
                new Utility("link", "添加自定义索引", new Runnable() {
                    @Override public void run() { addIndexDialog(); }
                }),
                new Utility("download", "导入 .bplugin 文件", new Runnable() {
                    @Override public void run() { pickPackage(); }
                }),
                new Utility("eye", "信任等级说明", new Runnable() {
                    @Override public void run() { showTrustDialog(); }
                })}));
    }

    private void renderInstalled() {
        List<InstalledPlugin> installed = PluginRegistry.installed(this);
        PluginPrefs prefs = new PluginPrefs(this, profile);
        if (installed.isEmpty()) {
            content.addView(emptyState("folder", "还没有安装第三方插件",
                    "内置能力（RSS 订阅源、关键词标签）随应用提供，无需安装。安装后的插件会显示在这里，可随时停用或卸载。",
                    new LinearLayout.LayoutParams(-1, -2)));
            content.addView(utilityCard("导入", new Utility[]{
                    new Utility("download", "导入 .bplugin 文件", new Runnable() {
                        @Override public void run() { pickPackage(); }
                    }),
                    new Utility("grid", "去发现插件", new Runnable() {
                        @Override public void run() { switchTab("discover"); }
                    })}));
            return;
        }

        LinearLayout list = card();
        list.addView(cardHeader("已安装", installed.size() + " 个"));
        boolean first = true;
        for (InstalledPlugin plugin : installed) {
            addRow(list, installedRow(plugin, prefs), first);
            first = false;
        }
        content.addView(list);

        content.addView(utilityCard("导入", new Utility[]{
                new Utility("download", "导入 .bplugin 文件", new Runnable() {
                    @Override public void run() { pickPackage(); }
                }),
                new Utility("grid", "去发现插件", new Runnable() {
                    @Override public void run() { switchTab("discover"); }
                })}));
    }

    private LinearLayout busyCard() {
        LinearLayout card = card();
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar spinner = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        header.addView(spinner, new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout texts = column();
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(-1, -2);
        textParams.leftMargin = dp(12);
        texts.addView(rowText(busyLabel.isEmpty() ? "正在处理…" : busyLabel, ReaderUi.INK));
        header.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(header);
        return card;
    }

    // --- rows -----------------------------------------------------------------

    private LinearLayout entryRow(final MarketClient.Entry entry) {
        LinearLayout row = rowItem();
        row.setContentDescription(entry.name + " " + entry.version);
        row.addView(monogram(entry.name, TINT_BLUE, ReaderUi.BLUE));
        LinearLayout texts = column();
        TextView name = rowText(entry.name, ReaderUi.INK);
        name.setTypeface(Typeface.create(ReaderUi.FONT, Typeface.BOLD));
        texts.addView(name);
        String author = entry.author.isEmpty() ? "未提供开发者" : entry.author;
        texts.addView(rowMeta(author + " · " + entry.trustLabel()));
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, -2, 1f);
        textParams.leftMargin = dp(14);
        row.addView(texts, textParams);

        String installed = PluginRegistry.currentVersion(this, entry.id);
        if (entry.revoked) {
            row.addView(pill("已下架", TINT_DANGER, ReaderUi.DANGER));
        } else if (!entry.installable()) {
            row.addView(pill("不可安装", TINT_GRAY, ReaderUi.MUTED));
        } else if (installed.isEmpty()) {
            row.addView(pill("安装", TINT_BLUE, ReaderUi.BLUE));
        } else if (newer(entry.version, installed)) {
            row.addView(pill("更新", TINT_BLUE, ReaderUi.BLUE));
        } else {
            row.addView(pill("已安装", TINT_GRAY, ReaderUi.MUTED));
        }
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View ignored) {
                if (!entry.installable()) { showDetail(entry); return; }
                showEntrySheet(entry);
            }
        });
        return row;
    }

    private LinearLayout installedRow(final InstalledPlugin plugin, final PluginPrefs prefs) {
        final boolean enabled = prefs.isEnabled(plugin.id);
        final boolean paused = enabled && !prefs.canReceive(plugin.id);
        int tint = paused ? TINT_DANGER : enabled ? TINT_BLUE : TINT_GRAY;
        int ink = paused ? ReaderUi.DANGER : enabled ? ReaderUi.BLUE : ReaderUi.MUTED;

        LinearLayout row = rowItem();
        row.setContentDescription(plugin.manifest.name + " " + (paused ? "已暂停" : enabled ? "已启用" : "已停用"));
        row.addView(monogram(plugin.manifest.name, tint, ink));
        LinearLayout texts = column();
        TextView name = rowText(plugin.manifest.name, ReaderUi.INK);
        name.setTypeface(Typeface.create(ReaderUi.FONT, Typeface.BOLD));
        texts.addView(name);
        texts.addView(rowMeta(plugin.version + " · " + plugin.trust.label));
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, -2, 1f);
        textParams.leftMargin = dp(14);
        row.addView(texts, textParams);
        row.addView(pill(paused ? "暂停" : enabled ? "已启用" : "已停用", tint, ink));
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View ignored) { showPluginSheet(plugin, prefs); }
        });
        return row;
    }

    private LinearLayout rowItem() {
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(12), dp(12));
        row.setMinimumHeight(dp(64));
        row.setBackground(pressable(0x0f19232d));
        row.setClickable(true);
        row.setFocusable(true);
        return row;
    }

    private TextView monogram(String name, int backgroundTint, int ink) {
        String letter = name == null || name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase();
        TextView tile = ReaderUi.text(this, letter, SP_ROW, ink);
        tile.setTypeface(Typeface.create(ReaderUi.FONT, Typeface.BOLD));
        tile.setGravity(Gravity.CENTER);
        GradientDrawable background = new GradientDrawable();
        background.setColor(backgroundTint);
        background.setCornerRadius(dp(12));
        tile.setBackground(background);
        tile.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return tile;
    }

    private TextView pill(String label, int backgroundTint, int ink) {
        TextView pill = ReaderUi.text(this, label, SP_TINY, ink);
        pill.setGravity(Gravity.CENTER);
        GradientDrawable background = new GradientDrawable();
        background.setColor(backgroundTint);
        background.setCornerRadius(dp(20));
        pill.setBackground(background);
        pill.setPadding(dp(10), dp(4), dp(10), dp(4));
        return pill;
    }

    private void addRow(LinearLayout card, View row, boolean first) {
        if (!first) {
            View divider = new View(this);
            divider.setBackgroundColor(ReaderUi.LINE);
            LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(-1, dp(1));
            dividerParams.leftMargin = dp(70);
            card.addView(divider, dividerParams);
        }
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    // --- cards ----------------------------------------------------------------

    private LinearLayout card() {
        LinearLayout card = column();
        GradientDrawable background = new GradientDrawable();
        background.setColor(ReaderUi.SURFACE);
        background.setCornerRadius(dp(16));
        card.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(16);
        card.setLayoutParams(params);
        return card;
    }

    private TextView cardHeader(String label, String count) {
        TextView header = ReaderUi.text(this, label + "  ·  " + count, SP_TINY, ReaderUi.MUTED);
        header.setLetterSpacing(0.06f);
        header.setPadding(dp(16), dp(14), dp(16), dp(8));
        return header;
    }

    private static final class Utility {
        final String glyph;
        final String label;
        final Runnable action;

        Utility(String glyph, String label, Runnable action) {
            this.glyph = glyph;
            this.label = label;
            this.action = action;
        }
    }

    private LinearLayout utilityCard(String header, Utility[] items) {
        LinearLayout card = card();
        card.addView(cardHeader(header, String.valueOf(items.length)));
        boolean first = true;
        for (final Utility item : items) {
            LinearLayout row = row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(12), dp(10));
            row.setMinimumHeight(dp(52));
            row.setBackground(pressable(0x0f19232d));
            ImageView glyph = new ImageView(this);
            glyph.setImageDrawable(ReaderUi.icon(this, item.glyph, ReaderUi.MUTED));
            row.addView(glyph, new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView label = rowText(item.label, ReaderUi.INK);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, -2, 1f);
            labelParams.leftMargin = dp(18);
            row.addView(label, labelParams);
            ImageView chevron = new ImageView(this);
            chevron.setImageDrawable(ReaderUi.icon(this, "next", ReaderUi.DISABLED));
            row.addView(chevron, new LinearLayout.LayoutParams(dp(18), dp(18)));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View ignored) { item.action.run(); }
            });
            addRow(card, row, first);
            first = false;
        }
        return card;
    }

    private LinearLayout emptyState(String glyphName, String title, String body,
            LinearLayout.LayoutParams params) {
        LinearLayout panel = column();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(dp(8), dp(28), dp(8), dp(20));
        ImageView glyph = new ImageView(this);
        glyph.setImageDrawable(ReaderUi.icon(this, glyphName, ReaderUi.DISABLED));
        panel.addView(glyph, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView heading = ReaderUi.text(this, title, SP_ROW, ReaderUi.INK);
        heading.setTypeface(Typeface.create(ReaderUi.FONT, Typeface.BOLD));
        heading.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(-1, -2);
        headingParams.topMargin = dp(12);
        panel.addView(heading, headingParams);
        TextView description = rowMeta(body);
        description.setGravity(Gravity.CENTER);
        description.setLineSpacing(dp(3), 1.2f);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, -2);
        bodyParams.topMargin = dp(6);
        panel.addView(description, bodyParams);
        return panel;
    }

    // --- sheets ---------------------------------------------------------------

    private void showEntrySheet(final MarketClient.Entry entry) {
        List<String> labels = new ArrayList<String>();
        List<Runnable> actions = new ArrayList<Runnable>();
        List<Boolean> dangers = new ArrayList<Boolean>();
        String installed = PluginRegistry.currentVersion(this, entry.id);
        if (entry.installable()) {
            labels.add(installed.isEmpty() ? "安装 " + entry.version
                    : newer(entry.version, installed) ? "更新到 " + entry.version : "重新安装");
            actions.add(new Runnable() {
                @Override public void run() { installEntry(entry); }
            });
            dangers.add(Boolean.FALSE);
        }
        labels.add("查看详情与校验值");
        actions.add(new Runnable() {
            @Override public void run() { showDetail(entry); }
        });
        dangers.add(Boolean.FALSE);
        showChoiceSheet(entry.name, labels, actions, dangers);
    }

    private void showPluginSheet(final InstalledPlugin plugin, final PluginPrefs prefs) {
        final boolean enabled = prefs.isEnabled(plugin.id);
        List<String> labels = new ArrayList<String>();
        List<Runnable> actions = new ArrayList<Runnable>();
        List<Boolean> dangers = new ArrayList<Boolean>();
        labels.add(enabled ? "停用" : "启用");
        actions.add(new Runnable() {
            @Override public void run() { togglePlugin(plugin); }
        });
        dangers.add(Boolean.FALSE);
        List<PluginManifest.PageDecl> pages = plugin.manifest.ui == null ? null : plugin.manifest.ui.pages;
        if (pages != null && !pages.isEmpty()) {
            labels.add("打开插件页面");
            actions.add(new Runnable() {
                @Override public void run() { openPluginPage(plugin); }
            });
            dangers.add(Boolean.FALSE);
        }
        labels.add("查看权限");
        actions.add(new Runnable() {
            @Override public void run() { showPermissionSheet(plugin); }
        });
        dangers.add(Boolean.FALSE);
        labels.add("运行日志");
        actions.add(new Runnable() {
            @Override public void run() { showLogs(plugin); }
        });
        dangers.add(Boolean.FALSE);
        if (hasSettings(plugin)) {
            labels.add("插件设置");
            actions.add(new Runnable() {
                @Override public void run() { editSettings(plugin); }
            });
            dangers.add(Boolean.FALSE);
        }
        String previous = PluginRegistry.previousVersion(this, plugin.id);
        if (!previous.isEmpty()) {
            labels.add("回滚到 " + previous);
            actions.add(new Runnable() {
                @Override public void run() { rollback(plugin); }
            });
            dangers.add(Boolean.FALSE);
        }
        labels.add("导出 .bplugin");
        actions.add(new Runnable() {
            @Override public void run() { exportPlugin(plugin); }
        });
        dangers.add(Boolean.FALSE);
        labels.add("分享插件包");
        actions.add(new Runnable() {
            @Override public void run() { sharePlugin(plugin); }
        });
        dangers.add(Boolean.FALSE);
        labels.add("卸载插件");
        actions.add(new Runnable() {
            @Override public void run() { confirmUninstall(plugin); }
        });
        dangers.add(Boolean.TRUE);
        showChoiceSheet(plugin.manifest.name, labels, actions, dangers);
    }

    /** Opens one plugin-owned HTML page; multiple pages are chosen by title first. */
    private void openPluginPage(final InstalledPlugin plugin) {
        final List<PluginManifest.PageDecl> pages = plugin.manifest.ui == null ? null : plugin.manifest.ui.pages;
        if (pages == null || pages.isEmpty()) return;
        if (pages.size() == 1) { launchPluginPage(plugin, pages.get(0)); return; }
        List<String> labels = new ArrayList<String>();
        List<Runnable> actions = new ArrayList<Runnable>();
        List<Boolean> dangers = new ArrayList<Boolean>();
        for (final PluginManifest.PageDecl page : pages) {
            if (page == null) continue;
            labels.add(page.title);
            actions.add(new Runnable() {
                @Override public void run() { launchPluginPage(plugin, page); }
            });
            dangers.add(Boolean.FALSE);
        }
        showChoiceSheet("打开插件页面", labels, actions, dangers);
    }

    private void launchPluginPage(InstalledPlugin plugin, PluginManifest.PageDecl page) {
        startActivity(new Intent(this, PluginPageActivity.class)
                .putExtra(PluginPageActivity.EXTRA_PROFILE, profile)
                .putExtra(PluginPageActivity.EXTRA_PLUGIN_ID, plugin.id)
                .putExtra(PluginPageActivity.EXTRA_PAGE_ID, page.id));
    }

    private void showPermissionSheet(InstalledPlugin plugin) {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(12));
        List<String> wires = plugin.manifest.permissions == null
                ? new ArrayList<String>() : PluginPermission.toWires(plugin.manifest.permissions);
        if (wires.isEmpty()) {
            form.addView(rowMeta("这个插件没有声明任何权限。"));
        }
        for (String wire : wires) {
            boolean sensitive = "notices.read:body".equals(wire) || "network.fetch".equals(wire)
                    || "ai.invoke".equals(wire);
            LinearLayout row = row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView dot = ReaderUi.text(this, sensitive ? "!" : "·", SP_LABEL,
                    sensitive ? ReaderUi.DANGER : ReaderUi.DISABLED);
            dot.setPadding(0, 0, dp(10), 0);
            row.addView(dot);
            row.addView(rowMeta(sensitive(wire)));
            form.addView(row);
        }
        form.addView(rowMeta("插件只在启用时运行；门户域名、Cookie 与 AI 密钥对插件始终不可见。"));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        show(new AlertDialog.Builder(this).setTitle(plugin.manifest.name + " · 权限").setView(scroll)
                .setPositiveButton("关闭", null).create());
    }

    private void showChoiceSheet(String title, List<String> labels, final List<Runnable> actions,
            List<Boolean> dangers) {
        LinearLayout form = column();
        form.setPadding(0, dp(4), 0, dp(8));
        for (int i = 0; i < labels.size(); i++) {
            final Runnable action = actions.get(i);
            boolean danger = dangers.get(i);
            TextView row = ReaderUi.text(this, labels.get(i), SP_ROW,
                    danger ? ReaderUi.DANGER : ReaderUi.INK);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(24), dp(14), dp(24), dp(14));
            row.setMinHeight(dp(48));
            row.setBackground(pressable(danger ? 0x14b3261e : 0x0f19232d));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View ignored) {
                    if (menuDialog != null) { menuDialog.dismiss(); menuDialog = null; }
                    action.run();
                }
            });
            form.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        menuDialog = new AlertDialog.Builder(this).setTitle(title).setView(scroll).create();
        show(menuDialog);
    }

    private void showDetail(final MarketClient.Entry entry) {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(12));
        form.addView(rowMeta(entry.description));
        form.addView(detailLine("开发者", entry.author.isEmpty() ? "未提供" : entry.author));
        form.addView(detailLine("版本", entry.version));
        form.addView(detailLine("信任等级", entry.trustLabel()));
        if (!entry.changelog.isEmpty()) form.addView(detailLine("更新日志", entry.changelog));
        if (!entry.homepage.isEmpty()) form.addView(detailLine("主页", entry.homepage));
        form.addView(detailLine("SHA-256", entry.sha256.isEmpty() ? "未提供" : entry.sha256));
        form.addView(rowMeta("下载时会校验 SHA-256：它只保证下载内容与索引登记一致，不代表开发者身份，也不代表代码已审核。"));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(entry.name).setView(scroll)
                .setPositiveButton(entry.installable() ? "安装" : "关闭", null)
                .setNegativeButton("关闭", null).create();
        if (entry.installable()) {
            dialog.setOnShowListener(new DialogInterface.OnShowListener() {
                @Override public void onShow(DialogInterface ignored) {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View ignored) {
                            dialog.dismiss();
                            installEntry(entry);
                        }
                    });
                }
            });
        }
        show(dialog);
    }

    private LinearLayout detailLine(String label, String value) {
        LinearLayout box = column();
        box.setPadding(0, dp(10), 0, 0);
        TextView key = ReaderUi.text(this, label, SP_TINY, ReaderUi.MUTED);
        box.addView(key);
        box.addView(rowMeta(value));
        return box;
    }

    private void showTrustDialog() {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(12));
        form.addView(trustLine("官方验证", "平台维护者确认过该仓库与发布者。", ReaderUi.BLUE));
        form.addView(trustLine("社区签名", "开发者自签名。签名只证明这个包来自同一发布者，不代表代码安全。", ReaderUi.INK));
        form.addView(trustLine("本地导入", "你自己选择并导入的文件，没有平台或开发者的任何背书。", ReaderUi.MUTED));
        form.addView(trustLine("未验证", "缺少签名或签名无法校验，安装后默认停用。", ReaderUi.DANGER));
        form.addView(rowMeta("市场索引只登记 SHA-256 校验值：它是完整性校验，不是开发者身份认证。"));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        show(new AlertDialog.Builder(this).setTitle("信任等级").setView(scroll)
                .setPositiveButton("明白了", null).create());
    }

    private LinearLayout trustLine(String title, String description, int color) {
        LinearLayout box = column();
        box.setPadding(0, dp(8), 0, dp(8));
        TextView heading = ReaderUi.text(this, title, SP_BODY, color);
        heading.setTypeface(Typeface.create(ReaderUi.FONT, Typeface.BOLD));
        box.addView(heading);
        box.addView(rowMeta(description));
        return box;
    }

    private void showLogs(InstalledPlugin plugin) {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(12));
        List<String> lines = PluginLogStore.open(this).tail(plugin.id, 80);
        if (lines.isEmpty()) {
            form.addView(rowMeta("还没有运行日志。插件被事件触发后，这里会显示它的运行记录。"));
        } else {
            for (String line : lines) {
                TextView text = ReaderUi.text(this, line, SP_TINY, ReaderUi.MUTED);
                text.setLineSpacing(dp(2), 1.1f);
                text.setPadding(0, dp(4), 0, 0);
                form.addView(text);
            }
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        show(new AlertDialog.Builder(this).setTitle(plugin.manifest.name + " · 运行日志").setView(scroll)
                .setPositiveButton("关闭", null).create());
    }

    private void editSettings(final InstalledPlugin plugin) {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(12));
        final CampusNoticeStore store = new CampusNoticeStore(this, profile);
        final List<String> keys = new ArrayList<String>();
        final List<EditText> inputs = new ArrayList<EditText>();
        for (PluginManifest.SettingField field : plugin.manifest.ui.settingsSchema) {
            TextView label = ReaderUi.text(this, field.key, SP_LABEL, ReaderUi.MUTED);
            label.setPadding(0, dp(10), 0, dp(2));
            form.addView(label);
            EditText input = new EditText(this);
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            String current = store.pluginState(plugin.id, "setting." + field.key);
            input.setText(current == null ? "" : current);
            form.addView(input);
            keys.add(field.key);
            inputs.add(input);
        }
        form.addView(rowMeta("设置由插件声明，保存在平台侧，卸载插件时删除。"));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(plugin.manifest.name + " · 设置")
                .setView(scroll).setPositiveButton("保存", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        try {
                            for (int i = 0; i < keys.size(); i++) {
                                String value = inputs.get(i).getText().toString();
                                if (value.isEmpty()) store.removePluginState(plugin.id, "setting." + keys.get(i));
                                else store.putPluginState(plugin.id, "setting." + keys.get(i), value,
                                        System.currentTimeMillis());
                            }
                            snack("设置已保存。");
                            dialog.dismiss();
                        } catch (RuntimeException invalid) {
                            snack("设置未保存：值过长或不受支持。");
                        } finally {
                            store.close();
                        }
                    }
                });
            }
        });
        show(dialog);
    }

    private void confirm(String title, String message, String positive, final Runnable action) {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton(positive, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface ignored, int which) { action.run(); }
                })
                .setNegativeButton("取消", null).create();
        show(dialog);
    }

    private void show(AlertDialog dialog) {
        if (dialog.getWindow() != null) ScreenPrivacy.protect(dialog.getWindow());
        dialog.show();
    }

    private void addIndexDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://example.com/market/index.json");
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(8));
        form.addView(rowMeta("索引必须是 HTTPS JSON（format=bcpp.market.index）。自定义索引里的插件同样按信任等级展示：地址是你添加的，不会因此变成官方。"));
        form.addView(input);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("添加索引").setView(scroll)
                .setPositiveButton("添加", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        String url = input.getText().toString().trim();
                        if (!PluginContract.isValidHttpsUrl(url)) {
                            snack("索引地址必须是以 https:// 开头的地址。");
                            return;
                        }
                        JSONArray custom = customIndexes();
                        custom.put(url);
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString("index." + profile, custom.toString()).apply();
                        dialog.dismiss();
                        refreshIndex();
                    }
                });
            }
        });
        show(dialog);
    }

    // --- plugin actions -------------------------------------------------------

    private void togglePlugin(final InstalledPlugin plugin) {
        final PluginPrefs prefs = new PluginPrefs(this, profile);
        final boolean next = !prefs.isEnabled(plugin.id);
        if (next && hasSensitivePermission(plugin)) {
            confirm("启用 " + plugin.manifest.name + "？", sensitiveSummary(plugin), "启用", new Runnable() {
                @Override public void run() { applyEnabled(plugin, next); }
            });
            return;
        }
        applyEnabled(plugin, next);
    }

    private void applyEnabled(final InstalledPlugin plugin, boolean next) {
        PluginPrefs prefs = new PluginPrefs(PluginCenterActivity.this, profile);
        prefs.setEnabled(plugin.id, next);
        PluginHost.reload(PluginCenterActivity.this, profile);
        snack(next ? "已启用 " + plugin.manifest.name : "已停用 " + plugin.manifest.name + "，阅读不受影响。");
        render();
    }

    private boolean hasSensitivePermission(InstalledPlugin plugin) {
        List<String> wires = plugin.manifest.permissions == null
                ? new ArrayList<String>() : PluginPermission.toWires(plugin.manifest.permissions);
        return wires.contains("notices.read:body") || wires.contains("ai.invoke")
                || wires.contains("network.fetch");
    }

    private String sensitiveSummary(InstalledPlugin plugin) {
        StringBuilder text = new StringBuilder("这个插件声明了需要你确认的权限：");
        List<String> wires = plugin.manifest.permissions == null
                ? new ArrayList<String>() : PluginPermission.toWires(plugin.manifest.permissions);
        for (String wire : wires) {
            if ("notices.read:body".equals(wire) || "ai.invoke".equals(wire) || "network.fetch".equals(wire)) {
                text.append("\n· ").append(sensitive(wire));
            }
        }
        text.append("\n\n插件只在启用时运行；你可以随时停用。");
        return text.toString();
    }

    private boolean hasSettings(InstalledPlugin plugin) {
        return plugin.manifest.ui != null && plugin.manifest.ui.settingsSchema != null
                && !plugin.manifest.ui.settingsSchema.isEmpty();
    }

    private void rollback(final InstalledPlugin plugin) {
        String previous = PluginRegistry.previousVersion(this, plugin.id);
        try {
            if (PluginInstaller.rollback(this, plugin.id)) {
                PluginHost.reload(this, profile);
                snack("已回滚到 " + previous + "。");
                render();
            } else snack("回滚失败：上一版本文件缺失。");
        } catch (IOException failure) {
            snack("回滚失败：" + (failure.getMessage() == null ? "文件不可读" : failure.getMessage()));
        }
    }

    private void confirmUninstall(final InstalledPlugin plugin) {
        confirm("卸载 " + plugin.manifest.name + "？",
                "将删除插件文件与它的插件设置。已产生的标签和摘要记录会保留（平台数据）。",
                "卸载", new Runnable() {
                    @Override public void run() {
                        try {
                            CampusNoticeStore store = new CampusNoticeStore(PluginCenterActivity.this, profile);
                            try {
                                PluginInstaller.uninstall(PluginCenterActivity.this, plugin.id, store);
                            } finally {
                                store.close();
                            }
                            PluginHost.reload(PluginCenterActivity.this, profile);
                            snack("已卸载 " + plugin.manifest.name + "。");
                            render();
                        } catch (IOException failure) {
                            snack("卸载失败：" + (failure.getMessage() == null ? "文件不可读" : failure.getMessage()));
                        }
                    }
                });
    }

    // --- flows ----------------------------------------------------------------

    private void refreshIndex() {
        if (busy) return;
        startBusy("正在获取市场索引…");
        final List<String> errors = new ArrayList<String>();
        task = worker.submit(new Runnable() {
            @Override public void run() {
                final List<MarketClient.Entry> merged = new ArrayList<MarketClient.Entry>();
                for (String address : indexUrls()) {
                    try {
                        merged.addAll(new MarketClient(address, "索引").fetchIndex());
                    } catch (IOException failure) {
                        errors.add(failure.getMessage() == null ? address : failure.getMessage());
                    }
                }
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!active()) return;
                        entries = merged;
                        finishBusy();
                        if (merged.isEmpty()) {
                            snack(errors.isEmpty() ? "索引里还没有插件。" : "获取失败：" + errors.get(0));
                        } else {
                            snack(errors.isEmpty() ? "已获取 " + merged.size() + " 个插件。"
                                    : "已获取 " + merged.size() + " 个；部分索引失败：" + errors.get(0));
                        }
                        render();
                    }
                });
            }
        });
    }

    private void installEntry(final MarketClient.Entry entry) {
        if (busy) return;
        final InstalledPlugin.Trust trust = "official".equals(entry.trust) ? InstalledPlugin.Trust.OFFICIAL
                : "community".equals(entry.trust) ? InstalledPlugin.Trust.COMMUNITY : InstalledPlugin.Trust.UNVERIFIED;
        startBusy("正在下载 " + entry.name + "…");
        task = worker.submit(new Runnable() {
            @Override public void run() {
                final File target = new File(getCacheDir(), "market-" + entry.id + "-" + System.nanoTime() + ".bplugin");
                String message;
                try {
                    new MarketClient(entry.downloadUrl, "市场").download(PluginCenterActivity.this, entry, target, null);
                    PluginInstaller.Result result = PluginInstaller.install(PluginCenterActivity.this, target, trust, entry.name);
                    PluginHost.reload(PluginCenterActivity.this, profile);
                    message = result.upgraded ? "已更新到 " + result.plugin.version + "，原有配置已保留。"
                            : "已安装 " + result.plugin.version + "，可在「已安装」里启用。";
                } catch (PluginPackage.Rejected rejected) {
                    message = "安装被拒绝：" + rejected.getMessage();
                } catch (IOException failure) {
                    message = "安装失败：" + (failure.getMessage() == null ? "下载或写入失败" : failure.getMessage());
                } finally {
                    if (target.exists()) target.delete();
                }
                final String text = message;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!active()) return;
                        finishBusy();
                        snack(text);
                        render();
                    }
                });
            }
        });
    }

    private void importFrom(final Uri uri) {
        if (busy) return;
        startBusy("正在校验插件包…");
        task = worker.submit(new Runnable() {
            @Override public void run() {
                final File copy = new File(getCacheDir(), "import-" + System.nanoTime() + ".bplugin");
                String message;
                try {
                    copyUri(uri, copy, PluginPackage.MAX_ZIP_BYTES);
                    PluginInstaller.Result result = PluginInstaller.install(PluginCenterActivity.this, copy,
                            InstalledPlugin.Trust.LOCAL, "本地导入");
                    PluginHost.reload(PluginCenterActivity.this, profile);
                    message = (result.upgraded ? "已更新到 " : "已安装 ") + result.plugin.manifest.name + " "
                            + result.plugin.version + "。";
                } catch (PluginPackage.Rejected rejected) {
                    message = "安装被拒绝：" + rejected.getMessage();
                } catch (IOException failure) {
                    message = "导入失败：" + (failure.getMessage() == null ? "文件无法读取" : failure.getMessage());
                } finally {
                    copy.delete();
                }
                final String text = message;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!active()) return;
                        finishBusy();
                        snack(text);
                        tab = "installed";
                        render();
                    }
                });
            }
        });
    }

    private void copyUri(Uri uri, File target, long limit) throws IOException {
        InputStream input;
        try {
            input = getContentResolver().openInputStream(uri);
        } catch (IOException failure) {
            throw new IOException("文件无法读取");
        }
        if (input == null) throw new IOException("文件无法读取");
        try {
            long total = 0;
            FileOutputStream output = new FileOutputStream(target);
            try {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) > 0) {
                    total += read;
                    if (total > limit) throw new IOException("文件超过 4 MiB 限制");
                    output.write(buffer, 0, read);
                }
            } finally {
                output.close();
            }
        } finally {
            input.close();
        }
    }

    private void pickPackage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "application/octet-stream", "application/zip", "application/x-zip-compressed"});
        try {
            startActivityForResult(intent, PICK_PACKAGE);
        } catch (ActivityNotFoundException unavailable) {
            snack("本机没有可用的文件选择器。");
        }
    }

    private void exportPlugin(InstalledPlugin plugin) {
        pendingExportPath = plugin.id + "-" + plugin.version;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, plugin.id + "-" + plugin.version + ".bplugin");
        try {
            startActivityForResult(intent, CREATE_EXPORT);
        } catch (ActivityNotFoundException unavailable) {
            snack("本机没有可用的文件保存器。");
        }
    }

    private void sharePlugin(InstalledPlugin plugin) {
        try {
            File dir = new File(getCacheDir(), "plugin-share");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("cache");
            File out = new File(dir, plugin.id + "-" + plugin.version + ".bplugin");
            PluginInstaller.export(this, plugin, out);
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".pluginshare", out);
            Intent share = new Intent(Intent.ACTION_SEND).setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_STREAM, uri);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(share, "分享插件包"));
        } catch (IOException failure) {
            snack("导出失败：" + (failure.getMessage() == null ? "文件不可写" : failure.getMessage()));
        } catch (IllegalArgumentException providerMissing) {
            snack("无法分享：文件提供器未配置。");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_PACKAGE && data.getData() != null) {
            importFrom(data.getData());
            return;
        }
        if (request == CREATE_EXPORT && data.getData() != null && pendingExportPath != null) {
            final Uri target = data.getData();
            final String name = pendingExportPath;
            pendingExportPath = null;
            final String[] message = new String[]{"已导出插件包。"};
            task = worker.submit(new Runnable() {
                @Override public void run() {
                    try {
                        InstalledPlugin plugin = null;
                        for (InstalledPlugin candidate : PluginRegistry.installed(PluginCenterActivity.this)) {
                            if (name.startsWith(candidate.id + "-")) { plugin = candidate; break; }
                        }
                        if (plugin == null) throw new IOException("插件不存在");
                        File temp = new File(getCacheDir(), "export-" + System.nanoTime() + ".bplugin");
                        PluginInstaller.export(PluginCenterActivity.this, plugin, temp);
                        InputStream input = new java.io.FileInputStream(temp);
                        java.io.OutputStream output;
                        try {
                            output = getContentResolver().openOutputStream(target, "wt");
                        } catch (IOException failure) {
                            input.close();
                            throw failure;
                        }
                        if (output == null) {
                            input.close();
                            throw new IOException("无法写入所选位置");
                        }
                        try {
                            byte[] buffer = new byte[8192];
                            int read;
                            while ((read = input.read(buffer)) > 0) output.write(buffer, 0, read);
                        } finally {
                            output.close();
                            input.close();
                        }
                        temp.delete();
                    } catch (IOException failure) {
                        message[0] = "导出失败：" + (failure.getMessage() == null ? "写入失败" : failure.getMessage());
                    }
                    main.post(new Runnable() {
                        @Override public void run() { if (active()) snack(message[0]); }
                    });
                }
            });
        }
    }

    // --- market indexes -------------------------------------------------------

    private List<String> indexUrls() {
        List<String> urls = new ArrayList<String>();
        urls.add(DEFAULT_INDEX);
        JSONArray custom = customIndexes();
        for (int i = 0; i < custom.length(); i++) {
            String value = custom.optString(i, "");
            if (!value.isEmpty() && !urls.contains(value)) urls.add(value);
        }
        return urls;
    }

    private JSONArray customIndexes() {
        try {
            return new JSONArray(getSharedPreferences(PREFS, MODE_PRIVATE).getString("index." + profile, "[]"));
        } catch (Exception malformed) {
            return new JSONArray();
        }
    }

    // --- transient state ------------------------------------------------------

    private void startBusy(String label) {
        busy = true;
        busyLabel = label;
        render();
    }

    private void finishBusy() {
        busy = false;
        busyLabel = "";
    }

    private void snack(String message) {
        if (snackBar == null) return;
        snackBar.setText(message);
        snackBar.setVisibility(View.VISIBLE);
        if (snackDismiss != null) main.removeCallbacks(snackDismiss);
        snackDismiss = new Runnable() {
            @Override public void run() { if (snackBar != null) snackBar.setVisibility(View.GONE); }
        };
        main.postDelayed(snackDismiss, 2800);
    }

    // --- view helpers ---------------------------------------------------------

    private TextView rowText(String value, int color) {
        TextView view = ReaderUi.text(this, value, SP_ROW, color);
        return view;
    }

    private TextView rowMeta(String value) {
        TextView view = ReaderUi.text(this, value, SP_LABEL, ReaderUi.MUTED);
        view.setLineSpacing(dp(2), 1.2f);
        return view;
    }

    private RippleDrawable pressable(int rippleColor) {
        GradientDrawable content = new GradientDrawable();
        content.setColor(ReaderUi.SURFACE);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private int dp(int value) { return ReaderUi.dp(this, value); }

    private static String sensitive(String wire) {
        if ("notices.read:body".equals(wire)) return "读取通知正文（敏感）";
        if ("notices.read:metadata".equals(wire)) return "读取通知标题";
        if ("network.fetch".equals(wire)) return "访问网络（受域名白名单限制）";
        if ("ai.invoke".equals(wire)) return "调用 AI（消耗你的配额）";
        if ("notices.patch".equals(wire)) return "写入标签等结果";
        if ("events.subscribe".equals(wire)) return "接收通知事件";
        if ("storage".equals(wire)) return "插件本地存储";
        if ("source.register".equals(wire)) return "添加信息源";
        if ("schedule.create".equals(wire)) return "日程建议";
        if ("notifications.suggest".equals(wire)) return "通知建议";
        return wire;
    }

    private boolean newer(String candidate, String installed) {
        return PluginRegistry.compareSemver(candidate, installed) > 0;
    }
}
