package org.campusreader.reader;

import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.ListView;
import android.widget.Toast;
import org.campusreader.auth.CampusApplication;
import org.campusreader.auth.CampusConfiguration;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.portal.CampusPortalParser;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** Native reader presentation bound to the local campus repository. */
public class ReaderActivity extends Activity {
    private enum CampusState { READY, TUNNEL_DISCONNECTED, ACCOUNT_CHANGED }

    private static final int AUTH = 100;
    private static final int PORTAL = 102;

    final ExecutorService worker = Executors.newSingleThreadExecutor();
    final ExecutorService network = Executors.newSingleThreadExecutor();
    final ExecutorService images = Executors.newFixedThreadPool(2);
    final CampusPortalParser parser = new CampusPortalParser();
    final DeferredPortalRefresh deferredPortalRefresh = new DeferredPortalRefresh();
    final Handler mainHandler = new Handler(Looper.getMainLooper());

    final SubscriptionManager subscriptions = new SubscriptionManager(this);
    final ReaderDrawer drawer = new ReaderDrawer(this);
    final TagDialogs tagDialogs = new TagDialogs(this);
    final ReaderDetailView detailView = new ReaderDetailView(this);
    final ReaderListController listController = new ReaderListController(this);

    SharedPreferences preferences;
    ReaderFilterState libraryFilter;
    KeywordRules keywordRules;
    boolean priorityOnly;
    boolean recommended = true;
    String selectedTopic = "";
    Dialog previewDialog;
    private boolean preferencesPrompted;
    private boolean summaryReceiverRegistered;
    private NoticeKey pendingOpenKey;
    private final BroadcastReceiver summaryUpdates = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (resumed && !detailVisible) loadCache();
        }
    };
    String profile;
    String source = CampusPortalParser.SOURCE;
    String sourceTitle = "校内通知";
    volatile int generation = 0;
    volatile long foregroundRequestGeneration;
    int filter = 0;
    int visibleLimit = 100;
    boolean busy = false;
    boolean detailVisible = false;
    boolean attemptedAutoRefresh = false;
    private long refreshSequence;
    String refreshingProfile = "";
    String refreshingSource = "";
    private String refreshMessage = "";
    boolean resumed = false;
    private boolean lastAccessReady = false;
    boolean portalVerified = false;
    private boolean portalPrompted = false;
    boolean portalLoginInFlight;
    private long pausedAt;
    private final Runnable readiness = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            boolean ready = PortalAccess.isReady(ReaderActivity.this);
            if (ready && !lastAccessReady) {
                applyAccount();
                if (!detailVisible) loadCache();
            }
            if (!ready && lastAccessReady) {
                portalVerified = false;
                message("当前网络暂时无法访问门户，缓存仍可阅读。");
            }
            lastAccessReady = ready;
            drawer.updateConnectionStatus();
            if (ready) drainPortalRefresh();
            mainHandler.postDelayed(this, 1000);
        }
    };
    CampusPortalParser.MoreRequest nextPage;
    private ListView list;
    String viewMode;
    private String lastMessage = "已缓存的通知可离线阅读。";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (PortalAccess.account(this).isEmpty()) {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }
        getWindow().setStatusBarColor(ReaderUi.SURFACE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        preferences = getSharedPreferences("reader-local", MODE_PRIVATE);
        viewMode = preferences.getString(
                "reader-view-mode", preferences.getBoolean("reader-card-style", true) ? "magazine" : "list");
        profile = PortalAccess.currentProfile(this);
        if (profile.isEmpty()) profile = preferences.getString(ReaderPreferences.lastProfileKey(), "local");
        recommended = preferences.getBoolean("recommended:" + profile, true);
        libraryFilter = ReaderFilterState.load(preferences, profile);
        keywordRules = KeywordRules.load(this, profile);
        ReaderNotifications.initialize(this);
        RefreshScheduler.schedule(this);
        subscriptions.load();
        if (state != null) {
            restoreInstanceState(state);
        } else {
            acceptNotification(getIntent());
        }
        if (detailVisible && pendingOpenKey != null) {
            NoticeKey key = pendingOpenKey;
            pendingOpenKey = null;
            detailView.open(key, this::showList);
        } else {
            showList();
            openPendingNotice();
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (preferences == null || profile == null) return;
        out.putString("state_profile", profile);
        NoticeKey active = detailVisible ? detailView.currentKey() : null;
        if (active == null && detailVisible) active = pendingOpenKey;
        out.putBoolean("state_detail_visible", detailVisible && active != null);
        if (detailVisible && active != null) {
            out.putString("state_detail_source", active.source);
            out.putString("state_detail_id", active.stableId);
        }
        listController.saveState(out);
    }

    private void restoreInstanceState(Bundle state) {
        if (!profile.equals(state.getString("state_profile", ""))) return;
        listController.restoreState(state);
        if (state.getBoolean("state_detail_visible", false)) {
            String detailSource = state.getString("state_detail_source", "");
            String detailId = state.getString("state_detail_id", "");
            if (detailSource != null && !detailSource.isEmpty() && detailId != null && !detailId.isEmpty()) {
                try {
                    pendingOpenKey = CampusNoticeStore.summaryKey(detailSource, detailId);
                    detailVisible = true;
                } catch (RuntimeException ignored) {
                    detailVisible = false;
                }
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing() || preferences == null) return;
        if (pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt >= 60_000L) {
            attemptedAutoRefresh = false;
            portalPrompted = false;
        }
        resumed = true;
        mainHandler.removeCallbacks(readiness);
        mainHandler.post(readiness);
        if (!summaryReceiverRegistered) {
            IntentFilter changes = new IntentFilter(AiAutoSummaries.ACTION_UPDATED);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(summaryUpdates, changes, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(summaryUpdates, changes);
            summaryReceiverRegistered = true;
        }
        AiAutoSummaries.kick(this);
        applyAccount();
        if (!preferencesPrompted && profile.startsWith("campus:") && !PreferenceProfile.isOnboardingDone(this, profile)) {
            preferencesPrompted = true;
            startActivity(new Intent(this, InterestsActivity.class).putExtra(InterestsActivity.EXTRA_PROFILE, profile));
            return;
        }
        KeywordRules updated = KeywordRules.load(this, profile);
        boolean changed = !updated.fingerprint().equals(keywordRules.fingerprint());
        keywordRules = updated;
        if (changed) {
            generation++;
            listController.resetScrollPosition();
            if (!detailVisible) {
                showList();
                return;
            }
        }
        if (!detailVisible) loadCache();
    }

    @Override protected void onPause() {
        foregroundRequestGeneration++;
        pausedAt = SystemClock.elapsedRealtime();
        resumed = false;
        mainHandler.removeCallbacks(readiness);
        if (summaryReceiverRegistered) {
            unregisterReceiver(summaryUpdates);
            summaryReceiverRegistered = false;
        }
        listController.closePreview();
        super.onPause();
    }

    private void applyAccount() {
        String account = PortalAccess.account(this);
        if (account != null && !account.trim().isEmpty()) {
            String current = PortalAccess.currentProfile(this);
            if (!current.equals(profile)) {
                listController.clearAccountData();
                selectedTopic = "";
                preferencesPrompted = false;
                profile = current;
                keywordRules = KeywordRules.load(this, profile);
                priorityOnly = false;
                source = CampusPortalParser.SOURCE;
                sourceTitle = "校内通知";
                filter = 0;
                visibleLimit = 100;
                preferences.edit().putString(ReaderPreferences.lastProfileKey(), profile).apply();
                libraryFilter = ReaderFilterState.load(preferences, profile);
                generation++;
                refreshSequence++;
                busy = false;
                refreshingProfile = "";
                refreshingSource = "";
                refreshMessage = "";
                nextPage = null;
                detailVisible = false;
                attemptedAutoRefresh = false;
                portalVerified = false;
                portalPrompted = false;
                // Account selection clears the previous session before login. Do not erase the newly verified cookies here.
                showList();
                drawer.updateConnectionStatus();
            }
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PORTAL) {
            portalLoginInFlight = false;
            if (result == RESULT_OK && data != null) {
                refreshAfterPortalLogin(data.getStringExtra(PortalLoginActivity.EXTRA_PROFILE));
            } else {
                message("门户恢复未完成，缓存可继续阅读；可从侧栏重新登录。");
            }
            return;
        }
        if (request == AUTH && result == RESULT_OK) {
            String account = PortalAccess.account(this);
            if (account != null && !account.trim().isEmpty()) {
                source = CampusPortalParser.SOURCE;
                sourceTitle = "校内通知";
                priorityOnly = false;
                filter = 0;
                applyAccount();
                showList();
                refresh(false);
            }
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        acceptNotification(intent);
        showList();
        openPendingNotice();
    }

    private void acceptNotification(Intent intent) {
        if (intent != null && profile.equals(intent.getStringExtra(ReaderNotifications.EXTRA_PROFILE))) {
            if (intent.hasExtra(NoticeReminders.EXTRA_SOURCE) && intent.hasExtra(NoticeReminders.EXTRA_ID)) {
                try {
                    pendingOpenKey = CampusNoticeStore.summaryKey(
                            intent.getStringExtra(NoticeReminders.EXTRA_SOURCE),
                            intent.getStringExtra(NoticeReminders.EXTRA_ID));
                } catch (RuntimeException ignored) {}
            }
            if (intent.getBooleanExtra(ReaderNotifications.EXTRA_UNREAD, false)) {
                source = CampusPortalParser.SOURCE;
                priorityOnly = intent.getBooleanExtra(ReaderNotifications.EXTRA_PRIORITY, false);
                sourceTitle = priorityOnly ? "重点关注" : "校内通知";
                filter = 1;
                libraryFilter = new ReaderFilterState();
                libraryFilter.save(preferences, profile);
            }
        }
    }

    private void openPendingNotice() {
        if (pendingOpenKey != null) {
            NoticeKey key = pendingOpenKey;
            pendingOpenKey = null;
            detailView.open(key);
        }
    }

    protected void showList() {
        listController.rememberListPosition();
        detailVisible = false;
        detailView.clearCurrent();
        detailView.destroy();
        list = listController.render(() -> drawer.attach(
                findViewById(R.id.reader_drawer_layout), findViewById(R.id.reader_drawer_content)));
        updateBusy();
        drawer.updateConnectionStatus();
        loadCache();
    }

    void onWillShowDetail() {
        listController.rememberListPosition();
        listController.captureSearchState();
        drawer.close();
        listController.cancelPendingSearch();
        detailVisible = true;
    }

    void loadCache() {
        listController.loadCache();
    }

    void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
    }

    void onSubscriptionAdded(String sourceKey, String title) {
        source = sourceKey;
        sourceTitle = title;
        priorityOnly = false;
        filter = 0;
        generation++;
        showList();
        message("本地订阅已添加；阅读状态保存在本机。");
    }

    void onSubscriptionRemoved(String sourceKey) {
        if (source.equals(sourceKey)) {
            source = CampusPortalParser.SOURCE;
            sourceTitle = "校内通知";
            generation++;
            showList();
        }
    }

    void openKeywordRules() {
        startActivity(new Intent(this, KeywordRulesActivity.class).putExtra("profile", profile));
    }

    void openSettings() {
        startActivity(new Intent(this, ReaderSettingsActivity.class).putExtra("profile", profile));
    }

    void connect() {
        startActivity(new Intent(this, LoginActivity.class));
    }

    void checkCampusPortal() {
        if (!CampusPortalParser.SOURCE.equals(source)) {
            listController.selectSource(CampusPortalParser.SOURCE, "校内通知", 0);
        }
        refresh(false);
    }

    String statusText() {
        return busy && profile.equals(refreshingProfile) && source.equals(refreshingSource) ? refreshMessage : lastMessage;
    }

    void updateBusy() {
        listController.updateBusy();
        drawer.updateConnectionStatus();
        drawer.renderStatus();
    }

    void message(String value) {
        lastMessage = value;
        drawer.renderStatus();
        if (resumed && !detailVisible && drawer.isAttached() && !drawer.isOpen()) {
            Toast.makeText(this, value, Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshUi(long requestId, String requestProfile, Runnable action) {
        runOnUiThread(() -> {
            if (!isDestroyed() && requestId == refreshSequence && requestProfile.equals(profile)) action.run();
        });
    }

    private void refreshAfterPortalLogin(String loginProfile) {
        if (loginProfile == null || !loginProfile.equals(profile)
                || campusState(loginProfile) == CampusState.ACCOUNT_CHANGED) {
            message("校园账号已变化，请使用当前账号重新登录信息门户。");
            return;
        }
        if (!CampusPortalParser.SOURCE.equals(source)) {
            source = CampusPortalParser.SOURCE;
            sourceTitle = "校内通知";
            filter = 0;
            generation++;
            showList();
        }
        deferredPortalRefresh.request(loginProfile);
        message(PortalAccess.isReady(this)
                ? "门户登录已返回；正在等待当前请求结束后刷新通知…"
                : "校园通道尚未恢复；恢复后将刷新通知，现有缓存仍可阅读。");
        drainPortalRefresh();
    }

    private boolean drainPortalRefresh() {
        if (isDestroyed() || !resumed || !deferredPortalRefresh.hasRequest() || SyncGate.isBusy()) return false;
        if (deferredPortalRefresh.takeIfReady(profile, busy, campusState(profile) == CampusState.READY)) {
            if (!CampusPortalParser.SOURCE.equals(source)) {
                source = CampusPortalParser.SOURCE;
                sourceTitle = "校内通知";
                filter = 0;
                generation++;
                showList();
            }
            refresh(false);
            return true;
        }
        return false;
    }

    protected void refresh(boolean loadMore) {
        refresh(loadMore, false);
    }

    void refresh(boolean loadMore, boolean forceBodyRefresh) {
        if (busy) return;
        final boolean campus = CampusPortalParser.SOURCE.equals(source);
        if (campus && !CampusConfiguration.isConfigured()) {
            message("北邮访问配置尚未就绪，请重新打开应用。");
            return;
        }
        if (campus) applyAccount();
        if (campus) attemptedAutoRefresh = true;
        if (loadMore && !campus) {
            visibleLimit = Math.min(1000, visibleLimit + 100);
            loadCache();
            return;
        }
        if (loadMore && nextPage == null) {
            message("请先刷新通知；当前分页结束时无需继续加载。");
            return;
        }
        final String p = profile;
        final String s = source;
        final long requestId = ++refreshSequence;
        final CampusPortalParser.MoreRequest request = loadMore ? nextPage : null;
        final SubscriptionManager.Subscription subscription = subscriptions.find(s);
        refreshingProfile = p;
        refreshingSource = s;
        refreshMessage = loadMore ? "正在加载下一页…" : campus ? (forceBodyRefresh ? "正在强制重新获取正文…" : "正在检查门户…") : "正在更新订阅…";
        busy = true;
        updateBusy();
        network.execute(() -> {
            try {
                if (campus) {
                    PortalAccess.probe(this);
                    if (request != null) {
                        CampusNoticeStore store = CampusNoticeStore.forProfile(this, p);
                        int offset = Integer.parseInt(request.parameters.get("start"));
                        if (offset >= store.getRetentionPolicy().maxCachedEntries) {
                            refreshUi(requestId, p, () -> message("已达到本轮加载上限，可在设置中调整正文条数。"));
                            return;
                        }
                    }
                    CampusSyncEngine.Result result = CampusSyncEngine.syncPage(
                            this, p, request, false, forceBodyRefresh, this::isDestroyed,
                            (completed, total) -> refreshUi(requestId, p, () -> {
                                portalVerified = true;
                                CampusApplication.auth().clearPortalAuthenticationRequired();
                                refreshMessage = "更新通知 " + completed + " / " + total;
                                drawer.updateConnectionStatus();
                                drawer.renderStatus();
                            }));
                    refreshUi(requestId, p, () -> {
                        if (campusState(p) == CampusState.ACCOUNT_CHANGED) return;
                        nextPage = result.nextPage;
                        if (s.equals(source)) visibleLimit = Math.min(1000, visibleLimit + result.saved);
                        switch (result.status) {
                            case SUCCESS:
                            case PARTIAL:
                                portalVerified = true;
                                CampusApplication.auth().clearPortalAuthenticationRequired();
                                message("已更新 " + result.saved + " 条，新增 " + result.newCount + " 条"
                                        + (result.failed > 0 ? "；部分内容未完成，可重试当前页" : "。"));
                                break;
                            case PORTAL_LOGIN_REQUIRED:
                                portalVerified = false;
                                CampusApplication.auth().markPortalAuthenticationRequired();
                                message("门户登录已过期，请登录信息门户；缓存及标签保留。");
                                if (s.equals(source) && !detailVisible) promptPortalLogin();
                                break;
                            case BUSY:
                                if (loadMore) message("后台正在刷新，请稍后再点加载更多；当前页已保留。");
                                else {
                                    deferredPortalRefresh.request(p);
                                    message("后台正在刷新，完成后将检查门户并更新通知。");
                                }
                                break;
                            case TUNNEL_REQUIRED:
                                portalVerified = false;
                                message("当前网络暂不可达门户，正在检查登录与连接。");
                                if (!loadMore && !detailVisible && !portalLoginInFlight) connect();
                                break;
                            case CANCELLED:
                            case ACCOUNT_CHANGED:
                                message("本次更新已停止，已获取内容保留，可稍后重试。");
                                break;
                            case PARSE_ERROR:
                                message("暂时无法识别门户内容，已缓存内容仍可阅读。");
                                break;
                            default:
                                message("更新未完成，请检查网络后重试；已缓存内容仍可阅读。");
                        }
                    });
                } else {
                    RssParser.Feed feed = subscriptions.refresh(this, p, subscription);
                    refreshUi(requestId, p, () -> message("订阅已更新 " + feed.items.size() + " 篇；阅读状态与标签保留。"));
                }
            } catch (Exception error) {
                refreshUi(requestId, p, () -> message("更新未完成，请检查网络或登录；已缓存内容仍可阅读。"));
            } finally {
                refreshUi(requestId, p, () -> {
                    busy = false;
                    refreshMessage = "";
                    updateBusy();
                    if (!detailVisible) loadCache();
                    drainPortalRefresh();
                });
            }
        });
    }

    private CampusState campusState(String expectedProfile) {
        String account = PortalAccess.account(this);
        if (account != null && !account.trim().isEmpty() && !expectedProfile.equals(MediaSafety.readerProfile(account))) {
            return CampusState.ACCOUNT_CHANGED;
        }
        return account != null && !account.trim().isEmpty() && PortalAccess.isReady(this)
                ? CampusState.READY : CampusState.TUNNEL_DISCONNECTED;
    }

    void setFlag(NoticeKey key, boolean read, boolean value, Runnable after) {
        final String p = profile;
        final int token = generation;
        worker.execute(() -> {
            try {
                CampusNoticeStore store = CampusNoticeStore.forProfile(this, p);
                if (read) store.setRead(key, value);
                else store.setLater(key, value);
                ui(token, () -> {
                    if (after != null) after.run();
                    else if (!detailVisible) loadCache();
                });
            } catch (Exception e) {
                ui(token, () -> Toast.makeText(this, "阅读状态保存失败，请重试", Toast.LENGTH_LONG).show());
            }
        });
    }

    private void promptPortalLogin() {
        if (!portalPrompted && !deferredPortalRefresh.hasRequest() && resumed && !detailVisible
                && PortalAccess.isReady(this) && new ReaderPreferences(this).isPortalAutoRestoreEnabled()) {
            portalPrompted = true;
            portalLogin(true);
        }
    }

    void portalLogin() {
        portalLogin(false);
    }

    private void portalLogin(boolean automatic) {
        if (portalLoginInFlight) return;
        if (automatic && !PortalSessionCoordinator.shouldAttempt(this, profile)) return;
        if (!PortalAccess.isReady(this)) {
            if (!automatic) connect();
            return;
        }
        portalLoginInFlight = true;
        startActivityForResult(new Intent(this, PortalLoginActivity.class)
                .putExtra(PortalLoginActivity.EXTRA_PROFILE, profile)
                .putExtra(PortalLoginActivity.EXTRA_MANAGE, !automatic)
                .putExtra(PortalLoginActivity.EXTRA_AUTOMATIC, automatic), PORTAL);
    }

    byte[] imageData(String p, String url) throws IOException {
        byte[] cached = ImageCacheMaintenance.read(this, p, url);
        if (cached != null) return cached;
        final boolean campus = ReaderHttp.isCampus(url);
        final ReaderPreferences requestPrefs = new ReaderPreferences(this);
        final long portalGeneration = requestPrefs.getPortalGeneration();
        final long foregroundGeneration = foregroundRequestGeneration;
        final BooleanSupplier cancelled = () -> foregroundGeneration != foregroundRequestGeneration
                || (campus && portalGeneration != requestPrefs.getPortalGeneration());
        ReaderHttp.RequestGuard guard = new ReaderHttp.RequestGuard(p, campus, Thread.currentThread(), cancelled);
        guard.check();
        ReaderHttp.Response response = ReaderHttp.get(url, 5 * 1024 * 1024, campus, cancelled);
        if (response.status != 200 || !response.mime.toLowerCase(Locale.ROOT).startsWith("image/")) {
            throw new IOException("Not an image");
        }
        guard.check();
        ImageCacheMaintenance.put(this, p, url, response.bytes);
        return response.bytes;
    }

    void ui(int token, Runnable action) {
        runOnUiThread(() -> {
            if (!isDestroyed() && token == generation) action.run();
        });
    }

    static String date(long time) {
        if (time == 0) return "未提供日期";
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new Date(time));
    }

    static String escape(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    @Override public void onBackPressed() {
        if (drawer.isOpen()) drawer.close();
        else if (detailVisible) showList();
        else if (!listController.closeSearchIfVisible()) super.onBackPressed();
    }

    @Override protected void onDestroy() {
        foregroundRequestGeneration++;
        if (summaryReceiverRegistered) {
            unregisterReceiver(summaryUpdates);
            summaryReceiverRegistered = false;
        }
        mainHandler.removeCallbacks(readiness);
        listController.destroy();
        detailView.destroy();
        worker.shutdown();
        network.shutdownNow();
        images.shutdownNow();
        super.onDestroy();
    }
}
