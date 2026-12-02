package org.campusreader.reader;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Toolbar;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeQuery;
import org.campusreader.notices.NoticeTag;
import org.campusreader.portal.CampusPortalParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** Notice list UI, home discovery/topic bars, search/filter controls, preview sheet, and cache loading. */
final class ReaderListController {
    private static final int BLUE = ReaderUi.BLUE;
    private static final int INK = ReaderUi.INK;
    private static final int MUTED = ReaderUi.MUTED;
    private static final int TYPE_LIST = 0;
    private static final int TYPE_MAGAZINE = 1;
    private static final int TYPE_CARD = 2;

    private final ReaderActivity activity;
    private final List<CachedNotice> rows = new ArrayList<>();
    private final Map<NoticeKey, String> summarySnippets = new HashMap<>();
    private final Map<NoticeKey, String> recommendationReasons = new HashMap<>();
    private final Map<NoticeKey, String> topicLabels = new HashMap<>();
    private final Set<String> inFlightThumbnails = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final LruCache<String, Bitmap> thumbnails = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private LinearLayout quickTags;
    private Dialog previewDialog;
    private TextView heading;
    private Button more;
    private ListView list;
    private TextView emptyTitle;
    private TextView emptyHint;
    private Button emptyAction;
    private Button emptyMore;
    private NoticeAdapter adapter;
    private Toolbar toolbar;
    private SwipeRefreshLayout swipeRefresh;
    private EditText searchInput;
    private Runnable pendingSearch;
    private int savedListPosition;
    private int savedListTop;
    private String savedListScope = "";
    private String listScope = "";
    private boolean restoreListPending;
    private boolean restoreScheduled;
    private boolean searchVisible;
    private String searchDraft = "";
    private long matchingCount;

    ReaderListController(ReaderActivity activity) {
        this.activity = activity;
    }

    ListView render(Runnable attachDrawer) {
        cancelPendingSearch();
        activity.setContentView(R.layout.reader_activity_reader);

        String source = activity.source;
        String sourceTitle = activity.sourceTitle;
        int filter = activity.filter;
        boolean recommended = activity.recommended;
        ReaderFilterState libraryFilter = activity.libraryFilter;

        toolbar = activity.findViewById(R.id.reader_toolbar);
        toolbar.setTitle(CampusPortalParser.SOURCE.equals(source) ? "北邮人信息" : sourceTitle);
        toolbar.setTitleTextColor(INK);
        toolbar.setNavigationIcon(ReaderUi.icon(activity, "menu", INK));
        toolbar.setNavigationContentDescription("打开导航");
        toolbar.setNavigationOnClickListener(v -> activity.drawer.toggle());
        toolbar.getMenu().clear();
        toolbar.getMenu().add(0, 1, 0, "阅读选项")
                .setIcon(ReaderUi.icon(activity, "eye", INK))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        toolbar.getMenu().add(0, 2, 1, "搜索通知")
                .setIcon(ReaderUi.icon(activity, "search", INK))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        toolbar.getMenu().add(0, 3, 2, "标为已读")
                .setIcon(ReaderUi.icon(activity, "check", INK))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) showReadingMenu(toolbar);
            else if (item.getItemId() == 2) toggleSearch();
            else markDisplayedRead();
            return true;
        });

        FrameLayout frame = activity.findViewById(R.id.reader_main_content);
        LinearLayout root = column();
        root.setBackgroundColor(ReaderUi.SURFACE);
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        if (CampusPortalParser.SOURCE.equals(source)) {
            String mode = filter == 2 ? "稍后读" : filter == 1 ? "未读" : recommended ? "为你推荐" : "最新";
            root.addView(ReaderDiscoveryBar.create(
                    activity, Arrays.asList("为你推荐", "最新", "未读", "稍后读"), mode, choice -> {
                        boolean rec = choice.equals("为你推荐");
                        int nextFilter = choice.equals("稍后读") ? 2 : choice.equals("未读") ? 1 : 0;
                        selectHomeTab(rec, nextFilter);
                    }));
            quickTags = column();
            root.addView(quickTags);
            renderQuickTags(Collections.emptyList());
        } else {
            quickTags = null;
        }

        LinearLayout searchRow = row();
        searchRow.setPadding(ReaderUi.dp(activity, 16), 0, ReaderUi.dp(activity, 8), 0);
        searchRow.setBackgroundColor(ReaderUi.SURFACE);
        searchInput = new EditText(activity);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(16);
        searchInput.setHint("搜索标题及缓存正文");
        searchInput.setTextColor(INK);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        String initialSearch = searchVisible || !searchDraft.isEmpty() ? searchDraft : libraryFilter.search;
        searchDraft = initialSearch;
        searchInput.setText(initialSearch);
        searchInput.setSelection(initialSearch.length());
        searchRow.addView(searchInput, new LinearLayout.LayoutParams(0, ReaderUi.dp(activity, 48), 1));
        searchRow.addView(icon("close", "清空并收起搜索", v -> {
            searchVisible = false;
            searchDraft = "";
            searchInput.setText("");
            searchRow.setVisibility(View.GONE);
            activity.hideKeyboard();
        }), new LinearLayout.LayoutParams(ReaderUi.dp(activity, 48), ReaderUi.dp(activity, 48)));
        searchVisible = searchVisible || !initialSearch.isEmpty();
        searchRow.setVisibility(searchVisible ? View.VISIBLE : View.GONE);
        root.addView(searchRow);
        searchInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence t, int start, int count, int after) {}

            public void onTextChanged(CharSequence t, int start, int before, int count) {
                cancelPendingSearch();
                searchDraft = t.toString();
                final String value = searchDraft.trim();
                pendingSearch = () -> {
                    ReaderFilterState currentFilter = activity.libraryFilter;
                    currentFilter.search = value;
                    currentFilter.save(activity.preferences, activity.profile);
                    resetScrollPosition();
                    applyFilterState(currentFilter);
                    loadCache();
                };
                activity.mainHandler.postDelayed(pendingSearch, 250);
            }

            public void afterTextChanged(Editable text) {}
        });
        searchInput.setOnEditorActionListener((v, action, event) -> {
            activity.hideKeyboard();
            return true;
        });

        list = new ListView(activity);
        list.setBackgroundColor(ReaderUi.SURFACE);
        list.setClipToPadding(false);
        list.setDivider(new ColorDrawable(ReaderUi.LINE));
        list.setDividerHeight(ReaderUi.dp(activity, 1));
        list.setSelector(new ColorDrawable(0xffedf3fb));
        LinearLayout footer = column();
        footer.setPadding(ReaderUi.dp(activity, 16), ReaderUi.dp(activity, 12), ReaderUi.dp(activity, 16), ReaderUi.dp(activity, 12));
        heading = text("", 12, MUTED);
        heading.setGravity(Gravity.CENTER);
        footer.addView(heading);
        more = ReaderUi.button(activity, "加载更多", v -> loadMoreNotices());
        footer.addView(more, new LinearLayout.LayoutParams(-1, ReaderUi.dp(activity, 48)));
        list.addFooterView(footer, null, false);
        adapter = new NoticeAdapter();
        list.setAdapter(adapter);
        listScope = scope();

        LinearLayout empty = column();
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(ReaderUi.dp(activity, 28), ReaderUi.dp(activity, 24), ReaderUi.dp(activity, 28), ReaderUi.dp(activity, 24));
        emptyTitle = text("", 20, INK);
        emptyTitle.setGravity(Gravity.CENTER);
        empty.addView(emptyTitle);
        emptyHint = text("", 14, MUTED);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(0, ReaderUi.dp(activity, 12), 0, ReaderUi.dp(activity, 18));
        empty.addView(emptyHint);
        emptyAction = ReaderUi.button(activity, "", null);
        empty.addView(emptyAction, new LinearLayout.LayoutParams(-2, ReaderUi.dp(activity, 48)));
        emptyMore = ReaderUi.button(activity, "加载更多", v -> loadMoreNotices());
        empty.addView(emptyMore, new LinearLayout.LayoutParams(-2, ReaderUi.dp(activity, 48)));

        FrameLayout content = new FrameLayout(activity);
        content.addView(list, new FrameLayout.LayoutParams(-1, -1));
        content.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);

        swipeRefresh = new SwipeRefreshLayout(activity);
        swipeRefresh.setColorSchemeColors(BLUE);
        swipeRefresh.addView(content);
        swipeRefresh.setOnChildScrollUpCallback((parent, child) -> list.canScrollVertically(-1));
        swipeRefresh.setOnRefreshListener(() -> {
            if (!activity.busy) {
                activity.refresh(false);
                activity.updateBusy();
            } else {
                swipeRefresh.setRefreshing(true);
            }
        });
        root.addView(swipeRefresh, new LinearLayout.LayoutParams(-1, 0, 1));

        list.setOnItemClickListener((p, v, pos, id) -> {
            if (pos < rows.size()) {
                rememberListPosition();
                activity.detailView.open(rows.get(pos).content.key);
            }
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= rows.size()) return false;
            showPreview(rows.get(pos));
            return true;
        });

        attachDrawer.run();
        restoreListPending = true;
        restoreScheduled = false;
        return list;
    }

    void rememberListPosition() {
        if (list != null && !activity.detailVisible && !restoreListPending) {
            savedListScope = listScope;
            savedListPosition = list.getFirstVisiblePosition();
            View first = list.getChildAt(0);
            savedListTop = first == null ? 0 : first.getTop();
        }
    }

    void captureSearchState() {
        if (searchInput != null && !activity.detailVisible) {
            searchVisible = ((View) searchInput.getParent()).getVisibility() == View.VISIBLE;
            searchDraft = searchInput.getText().toString();
        }
    }

    void saveState(Bundle out) {
        rememberListPosition();
        captureSearchState();
        out.putString("state_source", activity.source);
        out.putString("state_source_title", activity.sourceTitle);
        out.putInt("state_filter", activity.filter);
        out.putBoolean("state_recommended", activity.recommended);
        out.putBoolean("state_priority_only", activity.priorityOnly);
        out.putString("state_topic", activity.selectedTopic);
        out.putInt("state_visible_limit", activity.visibleLimit);
        if (activity.libraryFilter != null) {
            out.putString("state_filter_search", activity.libraryFilter.search);
            out.putString("state_filter_include", activity.libraryFilter.include);
            out.putString("state_filter_exclude", activity.libraryFilter.exclude);
            out.putBoolean("state_filter_all_tags", activity.libraryFilter.allTags);
            long[] tagIds = new long[activity.libraryFilter.tags.size()];
            int idx = 0;
            for (Long id : activity.libraryFilter.tags) tagIds[idx++] = id;
            out.putLongArray("state_filter_tags", tagIds);
        }
        out.putInt("list_pos", savedListPosition);
        out.putInt("list_top", savedListTop);
        out.putString("list_scope", savedListScope);
        out.putBoolean("search_visible", searchVisible);
        out.putString("search_draft", searchDraft);
    }

    void restoreState(Bundle state) {
        String savedSource = state.getString("state_source", "");
        if (savedSource != null && !savedSource.isEmpty()) activity.source = savedSource;
        String savedTitle = state.getString("state_source_title", "");
        if (savedTitle != null && !savedTitle.isEmpty()) activity.sourceTitle = savedTitle;
        activity.filter = state.getInt("state_filter", 0);
        activity.recommended = state.getBoolean("state_recommended", activity.recommended);
        activity.priorityOnly = state.getBoolean("state_priority_only", false);
        String savedTopic = state.getString("state_topic", "");
        activity.selectedTopic = savedTopic == null ? "" : savedTopic;
        activity.visibleLimit = Math.max(100, Math.min(1000, state.getInt("state_visible_limit", 100)));
        ReaderFilterState restored = new ReaderFilterState();
        String sSearch = state.getString("state_filter_search", activity.libraryFilter.search);
        String sInclude = state.getString("state_filter_include", activity.libraryFilter.include);
        String sExclude = state.getString("state_filter_exclude", activity.libraryFilter.exclude);
        restored.search = sSearch == null ? "" : sSearch;
        restored.include = sInclude == null ? "" : sInclude;
        restored.exclude = sExclude == null ? "" : sExclude;
        restored.allTags = state.getBoolean("state_filter_all_tags", activity.libraryFilter.allTags);
        long[] tagIds = state.getLongArray("state_filter_tags");
        if (tagIds != null) {
            for (long id : tagIds) {
                if (id > 0) restored.tags.add(id);
            }
        }
        activity.libraryFilter = restored;
        savedListPosition = Math.max(0, state.getInt("list_pos", 0));
        savedListTop = state.getInt("list_top", 0);
        String scope = state.getString("list_scope", "");
        savedListScope = scope == null ? "" : scope;
        searchVisible = state.getBoolean("search_visible", false);
        String draft = state.getString("search_draft", "");
        searchDraft = draft == null ? "" : draft;
        String trimmed = searchDraft.trim();
        if (!trimmed.equals(activity.libraryFilter.search)) {
            activity.libraryFilter.search = trimmed;
            activity.libraryFilter.save(activity.preferences, activity.profile);
        }
    }

    void resetScrollPosition() {
        savedListPosition = 0;
        savedListTop = 0;
    }

    void clearAccountData() {
        closePreview();
        summarySnippets.clear();
        recommendationReasons.clear();
        inFlightThumbnails.clear();
        searchVisible = false;
        searchDraft = "";
        rows.clear();
    }

    void cancelPendingSearch() {
        if (pendingSearch != null) activity.mainHandler.removeCallbacks(pendingSearch);
    }

    boolean closeSearchIfVisible() {
        if (searchInput != null && ((View) searchInput.getParent()).getVisibility() == View.VISIBLE) {
            ((View) searchInput.getParent()).setVisibility(View.GONE);
            searchVisible = false;
            activity.hideKeyboard();
            return true;
        }
        return false;
    }

    void closePreview() {
        if (previewDialog != null) {
            previewDialog.dismiss();
            previewDialog = null;
            activity.previewDialog = null;
        }
    }

    void destroy() {
        closePreview();
        cancelPendingSearch();
        inFlightThumbnails.clear();
        thumbnails.evictAll();
    }

    void updateBusy() {
        if (swipeRefresh != null && !activity.detailVisible) {
            swipeRefresh.setRefreshing(activity.busy && activity.source.equals(activity.refreshingSource));
        }
        if (more != null) {
            boolean busy = activity.busy;
            more.setEnabled(!busy);
            more.setAlpha(busy ? .4f : 1f);
            more.setText(busy ? "正在更新…" : "加载更多");
        }
        updateEmptyState();
    }

    void loadCache() {
        final String p = activity.profile;
        final String s = activity.source;
        final String queryScope = scope();
        final String topic = activity.selectedTopic;
        final int token = activity.generation;
        final int filter = activity.filter;
        final boolean focused = activity.priorityOnly;
        final boolean rank = activity.recommended && !focused && filter == 0 && CampusPortalParser.SOURCE.equals(s);
        final KeywordRules rules = activity.keywordRules;
        final NoticeQuery query = activity.libraryFilter.query(s, filter, 1000, rules, false);
        final int limit = activity.visibleLimit;
        activity.worker.execute(() -> {
            try {
                CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                store.enforceRetention();
                List<CachedNotice> candidates = store.query(query);
                if (focused) {
                    candidates.removeIf(item -> RecommendationEngine.priorityReason(activity, p, item, rules).isEmpty());
                }
                if (!topic.isEmpty()) {
                    candidates.removeIf(item -> !RecommendationEngine.matchesTopic(item, topic));
                }
                if (rank) candidates = RecommendationEngine.sort(activity, p, candidates);
                final long total = topic.isEmpty() && !focused ? store.count(query) : candidates.size();
                final List<CachedNotice> found = new ArrayList<>(candidates.subList(0, Math.min(limit, candidates.size())));
                final Map<NoticeKey, String> summaries = new HashMap<>();
                final Map<NoticeKey, String> reasons = new HashMap<>();
                final Map<NoticeKey, String> topics = new HashMap<>();
                List<NoticeKey> pendingAi = new ArrayList<>();
                for (CachedNotice item : found) {
                    AiSummaryPresentation.Cached cached = AiSummaryPresentation.loadCached(activity, p, item.content.key);
                    if (cached != null && !cached.snippet.isEmpty()) summaries.put(item.content.key, cached.snippet);
                    topics.put(item.content.key, String.join(" · ", RecommendationEngine.topics(item)));
                    if (rank) reasons.put(item.content.key, RecommendationEngine.reason(activity, p, item));
                    if (pendingAi.size() < 10 && item.bodyCached) pendingAi.add(item.content.key);
                }
                final List<NoticeTag> availableTags = store.listTags();
                AiAutoSummaries.enqueueVisible(activity, p, pendingAi);
                CampusNoticeStore.ConnectionState connection = store.connectionState(s);
                activity.ui(token, () -> {
                    if (activity.detailVisible || !queryScope.equals(scope())) return;
                    rows.clear();
                    rows.addAll(found);
                    summarySnippets.clear();
                    summarySnippets.putAll(summaries);
                    recommendationReasons.clear();
                    recommendationReasons.putAll(reasons);
                    topicLabels.clear();
                    topicLabels.putAll(topics);
                    adapter.notifyDataSetChanged();
                    renderQuickTags(availableTags);
                    updateEmptyState();
                    if (connection == CampusNoticeStore.ConnectionState.REAUTH_REQUIRED && !activity.busy) {
                        activity.message(activity.deferredPortalRefresh.hasRequest()
                                ? "门户登录已返回，等待校园通道恢复后验证；缓存仍可阅读。"
                                : "信息门户需要单独登录，请点击“登录信息门户”。已缓存内容和阅读状态仍保留。");
                    }
                    matchingCount = total;
                    heading.setText("已显示 " + found.size() + " / " + total + " 篇"
                            + (rank ? " · 按关注推荐" : "")
                            + (!topic.isEmpty() ? " · " + topic : "")
                            + (activity.libraryFilter.active() ? " · 已筛选" : "")
                            + (activity.keywordRules.hasBlocked() ? " · 已应用屏蔽词" : ""));
                    more.setVisibility(total > found.size() || CampusPortalParser.SOURCE.equals(s)
                            ? View.VISIBLE : View.GONE);
                    if (restoreListPending) {
                        if (queryScope.equals(savedListScope)) {
                            applyRestoredListPosition(queryScope);
                        } else {
                            restoreListPending = false;
                            list.setSelection(0);
                        }
                    } else if (!queryScope.equals(listScope)) {
                        list.setSelection(0);
                    }
                    listScope = queryScope;
                    if (activity.resumed
                            && new ReaderPreferences(activity).isRefreshOnOpen()
                            && CampusPortalParser.SOURCE.equals(s)
                            && !activity.busy
                            && !activity.portalLoginInFlight
                            && !activity.attemptedAutoRefresh) {
                        activity.attemptedAutoRefresh = true;
                        activity.refresh(false);
                    }
                });
            } catch (Exception e) {
                activity.ui(token, () -> activity.message("读取本地缓存失败；未修改缓存。"));
            }
            try {
                ImageCacheMaintenance.prune(activity, p);
            } catch (Exception ignored) {}
        });
    }

    private void applyRestoredListPosition(String queryScope) {
        final ListView targetList = list;
        final int pos = savedListPosition;
        final int top = savedListTop;
        targetList.setSelectionFromTop(pos, top);
        if (pos == 0 && top == 0) {
            restoreListPending = false;
            return;
        }
        if (restoreScheduled) return;
        restoreScheduled = true;
        Runnable apply = () -> {
            if (targetList == list && !activity.detailVisible && queryScope.equals(listScope)) {
                targetList.setSelectionFromTop(pos, top);
                restoreListPending = false;
            }
        };
        if (targetList.getChildCount() > 0 && targetList.getHeight() > 0) {
            targetList.post(apply);
            return;
        }
        targetList.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(
                    View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (b - t <= 0) return;
                targetList.removeOnLayoutChangeListener(this);
                targetList.post(apply);
            }
        });
    }

    private String scope() {
        ReaderFilterState lf = activity.libraryFilter;
        return activity.profile + "|" + activity.source + "|" + activity.priorityOnly + "|" + activity.recommended + "|"
                + activity.selectedTopic + "|" + activity.keywordRules.fingerprint() + "|" + activity.filter + "|"
                + lf.search + "|" + lf.include + "|" + lf.exclude + "|" + lf.tags;
    }

    private void renderQuickTags(List<NoticeTag> tags) {
        if (quickTags == null) return;
        quickTags.removeAllViews();
        List<String> labels = new ArrayList<>();
        labels.add("全部标签");
        labels.addAll(RecommendationEngine.TOPICS);
        labels.add("更多标签");
        String selectedTopic = activity.selectedTopic;
        String current = selectedTopic.isEmpty()
                ? (activity.libraryFilter.tags.isEmpty() ? "全部标签" : "更多标签")
                : selectedTopic;
        quickTags.addView(ReaderDiscoveryBar.create(activity, labels, current, choice -> {
            if (choice.equals("更多标签")) {
                showFilterDialog();
                return;
            }
            selectTopic(choice.equals("全部标签") ? "" : choice);
        }));
    }

    void setViewMode(String value) {
        activity.viewMode = value;
        activity.preferences.edit()
                .putString("reader-view-mode", value)
                .putBoolean("reader-card-style", "card".equals(value))
                .apply();
        activity.showList();
    }

    void clearFilters() {
        activity.filter = 0;
        activity.selectedTopic = "";
        searchVisible = false;
        searchDraft = "";
        activity.libraryFilter = new ReaderFilterState();
        activity.libraryFilter.save(activity.preferences, activity.profile);
        activity.generation++;
        activity.showList();
    }

    void selectHomeTab(boolean rec, int nextFilter) {
        activity.recommended = rec;
        activity.filter = nextFilter;
        activity.priorityOnly = false;
        activity.preferences.edit().putBoolean("recommended:" + activity.profile, rec).apply();
        activity.generation++;
        activity.showList();
    }

    void selectTopic(String topic) {
        activity.selectedTopic = topic;
        activity.libraryFilter.tags.clear();
        activity.libraryFilter.save(activity.preferences, activity.profile);
        activity.generation++;
        activity.showList();
    }

    void selectFilterOption(int nextFilter) {
        activity.filter = nextFilter;
        activity.generation++;
        activity.showList();
    }

    void applyFilterState(ReaderFilterState next) {
        activity.libraryFilter = next;
        activity.generation++;
    }

    void selectTag(NoticeTag tag) {
        searchVisible = false;
        searchDraft = "";
        activity.libraryFilter = new ReaderFilterState();
        activity.libraryFilter.tags.add(tag.id);
        activity.libraryFilter.save(activity.preferences, activity.profile);
        activity.source = CampusPortalParser.SOURCE;
        activity.sourceTitle = tag.name;
        activity.priorityOnly = false;
        activity.filter = 0;
        activity.generation++;
        activity.showList();
    }

    void filterByTag(NoticeTag tag) {
        activity.libraryFilter.tags.clear();
        activity.libraryFilter.tags.add(tag.id);
        activity.libraryFilter.save(activity.preferences, activity.profile);
        activity.generation++;
        activity.showList();
    }

    void onTagDeleted(String tagProfile, long tagId) {
        activity.libraryFilter.tags.remove(tagId);
        activity.libraryFilter.save(activity.preferences, tagProfile);
        loadCache();
    }

    void showPriority() {
        activity.selectedTopic = "";
        activity.recommended = false;
        activity.priorityOnly = true;
        activity.source = CampusPortalParser.SOURCE;
        activity.sourceTitle = "重点关注";
        activity.filter = 0;
        searchVisible = false;
        searchDraft = "";
        activity.libraryFilter = new ReaderFilterState();
        activity.libraryFilter.save(activity.preferences, activity.profile);
        activity.visibleLimit = 100;
        activity.nextPage = null;
        activity.generation++;
        activity.showList();
    }

    void selectSource(String key, String title, int selectedFilter) {
        activity.selectedTopic = "";
        activity.recommended = false;
        activity.priorityOnly = false;
        activity.source = key;
        activity.sourceTitle = title;
        activity.filter = selectedFilter;
        activity.visibleLimit = 100;
        activity.nextPage = null;
        searchVisible = false;
        searchDraft = "";
        activity.libraryFilter = new ReaderFilterState();
        activity.libraryFilter.save(activity.preferences, activity.profile);
        activity.generation++;
        activity.showList();
    }

    private void toggleSearch() {
        if (searchInput == null) return;
        View parent = (View) searchInput.getParent();
        if (parent.getVisibility() == View.VISIBLE) {
            parent.setVisibility(View.GONE);
            searchVisible = false;
            activity.hideKeyboard();
        } else {
            parent.setVisibility(View.VISIBLE);
            searchVisible = true;
            searchInput.requestFocus();
            ((InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE))
                    .showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void updateEmptyState() {
        if (emptyTitle == null) return;
        ReaderFilterState libraryFilter = activity.libraryFilter;
        KeywordRules keywordRules = activity.keywordRules;
        int filter = activity.filter;
        boolean priorityOnly = activity.priorityOnly;
        boolean busy = activity.busy;
        boolean filtered = libraryFilter.active() || filter != 0;
        if (keywordRules.loadFailed) {
            emptyTitle.setText("关键词规则暂时无法读取");
            emptyHint.setText("列表已暂停显示，缓存和阅读状态仍保留。可在关键词规则中重试读取或恢复上一版。");
            emptyAction.setText("检查关键词规则");
            emptyAction.setEnabled(true);
            emptyAction.setAlpha(1f);
            emptyAction.setOnClickListener(v -> activity.openKeywordRules());
            emptyMore.setVisibility(View.GONE);
            return;
        }
        emptyMore.setVisibility(CampusPortalParser.SOURCE.equals(activity.source) && activity.nextPage != null
                ? View.VISIBLE : View.GONE);
        emptyMore.setEnabled(!busy);
        emptyMore.setAlpha(busy ? .4f : 1f);
        emptyAction.setEnabled(filtered || priorityOnly || keywordRules.hasBlocked() || !busy);
        emptyAction.setAlpha(emptyAction.isEnabled() ? 1f : .4f);
        emptyTitle.setText(priorityOnly ? "暂无重点通知"
                : filtered || keywordRules.hasBlocked() ? "没有匹配的文章" : "暂无通知");
        emptyHint.setText(priorityOnly
                ? (keywordRules.hasPriority()
                        ? "当前缓存中没有匹配内容，可刷新或继续加载。屏蔽规则仍然优先。"
                        : "设置优先提醒词后，可在这里查看匹配内容。屏蔽规则仍然优先。")
                : keywordRules.hasBlocked()
                        ? "屏蔽词已应用。可在侧栏调整关键词规则；内容和阅读状态仍保留。"
                        : filtered
                                ? "切换阅读选项，或清除搜索与标签筛选。"
                                : "下拉刷新获取通知；校园连接入口位于侧栏。");
        emptyAction.setText(priorityOnly || keywordRules.hasBlocked()
                ? "关键词规则" : filtered ? "显示全部通知" : "刷新通知");
        emptyAction.setOnClickListener(v -> {
            if (priorityOnly || keywordRules.hasBlocked()) activity.openKeywordRules();
            else if (filtered) clearFilters();
            else activity.refresh(false);
        });
    }

    private void showReadingMenu(View anchor) {
        View options = activity.getLayoutInflater().inflate(R.layout.reader_art_options, null);
        PopupWindow popup = new PopupWindow(
                options,
                Math.min(ReaderUi.dp(activity, 308), activity.getResources().getDisplayMetrics().widthPixels - ReaderUi.dp(activity, 24)),
                -2,
                true);
        popup.setBackgroundDrawable(new ColorDrawable(ReaderUi.SURFACE));
        popup.setElevation(ReaderUi.dp(activity, 8));
        popup.setOutsideTouchable(true);
        int currentFilter = activity.filter;
        int[] filters = {R.id.reader_all_txt, R.id.reader_unread_txt, R.id.reader_star_txt};
        for (int i = 0; i < filters.length; i++) {
            final int index = i;
            TextView choice = options.findViewById(filters[i]);
            choice.setTextColor(currentFilter == i ? BLUE : INK);
            choice.setBackgroundColor(currentFilter == i ? 0xffeaf1ff : Color.TRANSPARENT);
            choice.setOnClickListener(v -> {
                popup.dismiss();
                selectFilterOption(index);
            });
        }
        String currentMode = activity.viewMode;
        int[] modes = {R.id.reader_list_button, R.id.reader_magazine_button, R.id.reader_card_button};
        String[] modeNames = {"list", "magazine", "card"};
        for (int i = 0; i < modes.length; i++) {
            final String mode = modeNames[i];
            View choice = options.findViewById(modes[i]);
            choice.setSelected(currentMode.equals(mode));
            choice.setBackgroundColor(currentMode.equals(mode) ? 0xffeaf1ff : Color.TRANSPARENT);
            choice.setOnClickListener(v -> {
                popup.dismiss();
                setViewMode(mode);
            });
        }
        options.findViewById(R.id.reader_item_settings).setOnClickListener(v -> {
            popup.dismiss();
            showLocalReadingActions();
        });
        popup.showAtLocation(activity.getWindow().getDecorView(), Gravity.TOP | Gravity.END, ReaderUi.dp(activity, 8), ReaderUi.dp(activity, 80));
    }

    private void showLocalReadingActions() {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("刷新通知");
        actions.add(() -> activity.refresh(false));
        if (CampusPortalParser.SOURCE.equals(activity.source)) {
            labels.add("强制重新获取本页正文");
            actions.add(() -> activity.refresh(false, true));
        }
        labels.add("搜索与标签筛选");
        actions.add(this::showFilterDialog);
        labels.add("清除当前筛选");
        actions.add(this::clearFilters);
        labels.add("阅读与缓存设置");
        actions.add(activity::openSettings);
        new AlertDialog.Builder(activity)
                .setTitle("阅读设置")
                .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .setNegativeButton("返回", null)
                .show();
    }

    private void markDisplayedRead() {
        List<NoticeKey> keys = new ArrayList<>();
        for (CachedNotice row : rows) {
            if (!row.read) keys.add(row.content.key);
        }
        if (keys.isEmpty()) {
            Toast.makeText(activity, "当前列表没有未读文章", Toast.LENGTH_SHORT).show();
            return;
        }
        final String p = activity.profile;
        final int token = activity.generation;
        new AlertDialog.Builder(activity)
                .setTitle("标为已读")
                .setMessage("将当前已加载列表中的 " + keys.size() + " 篇未读文章标为已读？稍后读和标签保留。")
                .setPositiveButton("标为已读", (d, w) -> activity.worker.execute(() -> {
                    try {
                        CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                        for (NoticeKey key : keys) store.setRead(key, true);
                        activity.ui(token, () -> {
                            loadCache();
                            activity.drawer.populate();
                        });
                    } catch (Exception e) {
                        activity.ui(token, () -> activity.message("部分阅读状态未能保存，请刷新列表确认。"));
                    }
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void loadMoreNotices() {
        if (activity.busy) return;
        final String p = activity.profile;
        final String s = activity.source;
        final int token = activity.generation;
        final NoticeQuery query = activity.libraryFilter.query(s, activity.filter, 1000, activity.keywordRules, activity.priorityOnly);
        activity.worker.execute(() -> {
            try {
                CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                long count = store.count(query);
                activity.ui(token, () -> {
                    if (count > activity.visibleLimit) {
                        if (activity.visibleLimit >= 1000) {
                            activity.message("已显示1000条本地记录，请用关键词或标签缩小范围。");
                            return;
                        }
                        activity.visibleLimit = Math.min(1000, activity.visibleLimit + 100);
                        loadCache();
                    } else if (CampusPortalParser.SOURCE.equals(s)) {
                        activity.refresh(true);
                    } else {
                        activity.message("已显示全部匹配的本地订阅文章，可刷新获取更新。");
                    }
                });
            } catch (Exception e) {
                activity.ui(token, () -> activity.message("本地记录读取失败"));
            }
        });
    }

    private void showPreview(CachedNotice cached) {
        closePreview();
        final String owner = activity.profile;
        final int token = activity.generation;
        LinearLayout page = column();
        page.setPadding(ReaderUi.dp(activity, 20), ReaderUi.dp(activity, 16), ReaderUi.dp(activity, 20), ReaderUi.dp(activity, 20));
        final BooleanSupplier owns = () -> owner.equals(activity.profile)
                && owner.equals(PortalAccess.currentProfile(activity))
                && token == activity.generation;

        TextView title = text(cached.content.title, 20, INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        page.addView(title);
        TextView meta = text(
                ReaderActivity.date(cached.content.publishedAtMillis)
                        + (cached.read ? " · 已读" : " · 未读") + " · 预览不标为已读",
                12, MUTED);
        meta.setPadding(0, ReaderUi.dp(activity, 8), 0, ReaderUi.dp(activity, 8));
        page.addView(meta);
        page.addView(AiSummaryPresentation.view(activity, owner, cached.content.key));
        page.addView(ReaderUi.button(activity, "查看正文", v -> {
            closePreview();
            if (owns.getAsBoolean()) activity.detailView.open(cached.content.key);
        }));

        LinearLayout actions = row();
        actions.addView(ReaderUi.button(activity, cached.later ? "取消稍后读" : "稍后读", v -> {
            closePreview();
            if (owns.getAsBoolean()) activity.setFlag(cached.content.key, false, !cached.later, null);
        }), new LinearLayout.LayoutParams(0, ReaderUi.dp(activity, 48), 1));
        actions.addView(ReaderUi.button(activity, cached.read ? "标为未读" : "标为已读", v -> {
            closePreview();
            if (owns.getAsBoolean()) activity.setFlag(cached.content.key, true, !cached.read, null);
        }), new LinearLayout.LayoutParams(0, ReaderUi.dp(activity, 48), 1));
        actions.addView(ReaderUi.button(activity, "标签", v -> {
            closePreview();
            if (owns.getAsBoolean()) activity.tagDialogs.editTags(cached.content.key);
        }), new LinearLayout.LayoutParams(0, ReaderUi.dp(activity, 48), 1));
        page.addView(actions);

        LinearLayout feedback = row();
        feedback.addView(ReaderUi.button(activity, "多推荐此类", v -> {
            if (owns.getAsBoolean()) preferenceFeedback(cached, true);
            else closePreview();
        }), new LinearLayout.LayoutParams(0, ReaderUi.dp(activity, 48), 1));
        feedback.addView(ReaderUi.button(activity, "不感兴趣", v -> {
            if (owns.getAsBoolean()) preferenceFeedback(cached, false);
            else closePreview();
        }), new LinearLayout.LayoutParams(0, ReaderUi.dp(activity, 48), 1));
        page.addView(feedback);

        page.addView(ReaderUi.button(activity, "设置时间提醒", v -> {
            closePreview();
            if (owns.getAsBoolean()) chooseReminder(cached);
        }));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(false);
        scroll.addView(page);
        Dialog dialog = new Dialog(activity);
        dialog.setContentView(scroll);
        previewDialog = dialog;
        activity.previewDialog = dialog;
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(ReaderUi.SURFACE));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(-1, Math.min(ReaderUi.dp(activity, 600), activity.getResources().getDisplayMetrics().heightPixels * 4 / 5));
        }
    }

    private void preferenceFeedback(CachedNotice cached, boolean more) {
        closePreview();
        final String p = activity.profile;
        final int token = activity.generation;
        activity.worker.execute(() -> {
            boolean saved = RecommendationEngine.feedback(activity, p, cached, more);
            activity.ui(token, () -> {
                activity.message(saved
                        ? (more ? "已记录，会增加相关主题的推荐" : "已记录，会减少相关主题的推荐；可在偏好中重置")
                        : "未更新推荐，可在关注偏好中开启学习或直接选择关注主题");
                loadCache();
            });
        });
    }

    private void chooseReminder(CachedNotice cached) {
        final String p = activity.profile;
        Calendar chosen = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
        chosen.add(Calendar.HOUR_OF_DAY, 1);
        new DatePickerDialog(activity, (date, y, m, d) -> {
            chosen.set(Calendar.YEAR, y);
            chosen.set(Calendar.MONTH, m);
            chosen.set(Calendar.DAY_OF_MONTH, d);
            new TimePickerDialog(activity, (time, h, minute) -> {
                chosen.set(Calendar.HOUR_OF_DAY, h);
                chosen.set(Calendar.MINUTE, minute);
                chosen.set(Calendar.SECOND, 0);
                chosen.set(Calendar.MILLISECOND, 0);
                long when = chosen.getTimeInMillis();
                activity.worker.execute(() -> {
                    boolean saved = NoticeReminders.schedule(activity, p, cached.content.key, when);
                    activity.runOnUiThread(() -> {
                        if (!activity.isDestroyed() && p.equals(activity.profile)) {
                            Toast.makeText(activity,
                                    saved ? "已设置时间提醒，实际到达可能受系统省电影响"
                                            : "提醒未保存，请选择未来一年内的时间（最多50条）",
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                });
            }, chosen.get(Calendar.HOUR_OF_DAY), chosen.get(Calendar.MINUTE), true).show();
        }, chosen.get(Calendar.YEAR), chosen.get(Calendar.MONTH), chosen.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void showFilterDialog() {
        final String p = activity.profile;
        final int token = activity.generation;
        activity.worker.execute(() -> {
            try {
                CampusNoticeStore store = CampusNoticeStore.forProfile(activity, p);
                List<NoticeTag> tags = store.listTags();
                activity.ui(token, () -> {
                    ReaderFilterState libraryFilter = activity.libraryFilter;
                    LinearLayout page = column();
                    page.setPadding(ReaderUi.dp(activity, 16), ReaderUi.dp(activity, 4), ReaderUi.dp(activity, 16), ReaderUi.dp(activity, 4));
                    ScrollView scroll = new ScrollView(activity);
                    scroll.addView(page);
                    EditText search = input(page, "关键词搜索（标题及仍缓存的正文）", libraryFilter.search);
                    EditText include = input(page, "必须包含的词（逗号分隔，全部满足）", libraryFilter.include);
                    EditText exclude = input(page, "排除的词（逗号分隔，任一命中隐藏）", libraryFilter.exclude);
                    CheckBox all = new CheckBox(activity);
                    all.setText("同时具有所有选中标签");
                    all.setChecked(libraryFilter.allTags);
                    page.addView(all);
                    List<CheckBox> choices = new ArrayList<>();
                    for (NoticeTag tag : tags) {
                        CheckBox c = new CheckBox(activity);
                        c.setText(tag.name);
                        c.setChecked(libraryFilter.tags.contains(tag.id));
                        page.addView(c);
                        choices.add(c);
                    }
                    page.addView(text("筛选只隐藏列表项，不删除通知；清理过的正文只检索标题。", 13, MUTED));
                    AlertDialog dialog = new AlertDialog.Builder(activity)
                            .setTitle("搜索与筛选")
                            .setView(scroll)
                            .setPositiveButton("应用", null)
                            .setNeutralButton("清除筛选", (d, w) -> {
                                ReaderFilterState reset = new ReaderFilterState();
                                reset.save(activity.preferences, p);
                                searchVisible = false;
                                searchDraft = "";
                                applyFilterState(reset);
                                activity.showList();
                            })
                            .setNegativeButton("取消", null)
                            .create();
                    dialog.show();
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                        ReaderFilterState next = new ReaderFilterState();
                        next.search = search.getText().toString().trim();
                        next.include = include.getText().toString().trim();
                        next.exclude = exclude.getText().toString().trim();
                        next.allTags = all.isChecked();
                        for (int i = 0; i < tags.size(); i++) {
                            if (choices.get(i).isChecked()) next.tags.add(tags.get(i).id);
                        }
                        try {
                            next.query(activity.source, activity.filter, 100);
                        } catch (IllegalArgumentException e) {
                            search.setError("每个词不超过256字，包含/排除词各最多50个");
                            return;
                        }
                        next.save(activity.preferences, p);
                        searchDraft = next.search;
                        searchVisible = !next.search.isEmpty();
                        applyFilterState(next);
                        dialog.dismiss();
                        activity.showList();
                    });
                });
            } catch (Exception e) {
                activity.ui(token, () -> activity.message("无法读取筛选条件"));
            }
        });
    }

    private static String thumbnailKey(String profile, String mode, String url) {
        return profile + "|" + mode + "|" + url;
    }

    private void requestThumbnail(String imageKey, String p, String mode, String url, int token) {
        if (!inFlightThumbnails.add(imageKey)) return;
        activity.images.execute(() -> {
            try {
                if (token != activity.generation || activity.isDestroyed()) return;
                byte[] bytes = activity.imageData(p, url);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                BitmapFactory.Options opts = new BitmapFactory.Options();
                int max = "card".equals(mode) ? 1000 : 300;
                opts.inSampleSize = 1;
                while (Math.max(bounds.outWidth, bounds.outHeight) / opts.inSampleSize > max * 2) {
                    opts.inSampleSize *= 2;
                }
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                if (bitmap != null) {
                    thumbnails.put(imageKey, bitmap);
                    activity.runOnUiThread(() -> {
                        if (!activity.isDestroyed() && token == activity.generation
                                && !activity.detailVisible && adapter != null) {
                            adapter.notifyDataSetChanged();
                        }
                    });
                }
            } catch (Exception ignored) {
            } finally {
                inFlightThumbnails.remove(imageKey);
            }
        });
    }

    private static final class RowHolder {
        final int viewType;
        final View root;
        final TextView title;
        final TextView summary;
        final TextView reason;
        final TextView origin;
        final TextView published;
        final ImageView star;
        final View offline;
        final ImageView readIcon;
        final ImageView image;
        final View gradient;

        RowHolder(View root, int viewType) {
            this.root = root;
            this.viewType = viewType;
            this.title = root.findViewById(R.id.reader_content_txt);
            this.summary = root.findViewById(R.id.reader_summary_txt);
            this.reason = root.findViewById(R.id.reader_reason_txt);
            this.origin = root.findViewById(R.id.reader_title_txt);
            this.published = root.findViewById(R.id.reader_date);
            this.star = root.findViewById(R.id.reader_image_star_lg);
            this.offline = root.findViewById(R.id.reader_image_offline);
            this.readIcon = root.findViewById(R.id.reader_image_read_lg);
            this.image = root.findViewById(R.id.reader_photo_preview);
            this.gradient = root.findViewById(R.id.reader_card_gradient);
            if (origin != null) origin.setTextColor(MUTED);
            if (published != null) published.setTextColor(MUTED);
            if (star != null) {
                star.setColorFilter(BLUE);
                star.setContentDescription("稍后读");
            }
            if (offline != null) offline.setVisibility(View.GONE);
            if (readIcon != null) readIcon.setColorFilter(ReaderUi.SURFACE);
            if (viewType == TYPE_CARD && gradient != null) gradient.setVisibility(View.GONE);
        }
    }

    private final class NoticeAdapter extends BaseAdapter {
        private final Typeface normalTypeface = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface boldTypeface = Typeface.create("sans-serif", Typeface.BOLD);

        @Override public int getCount() {
            return rows.size();
        }

        @Override public Object getItem(int position) {
            return rows.get(position);
        }

        @Override public long getItemId(int position) {
            return position;
        }

        @Override public int getViewTypeCount() {
            return 3;
        }

        @Override public int getItemViewType(int position) {
            CachedNotice cached = rows.get(position);
            String mode = activity.viewMode;
            if ("list".equals(mode) || !cached.bodyCached || !cached.content.hasImage()) return TYPE_LIST;
            String imageKey = thumbnailKey(activity.profile, mode, cached.content.imageUrls.get(0));
            if (thumbnails.get(imageKey) == null) return TYPE_LIST;
            return "card".equals(mode) ? TYPE_CARD : TYPE_MAGAZINE;
        }

        @Override public View getView(int position, View reused, ViewGroup parent) {
            final CachedNotice cached = rows.get(position);
            final String mode = activity.viewMode;
            final String p = activity.profile;
            final int token = activity.generation;
            Bitmap known = null;
            if (!"list".equals(mode) && cached.bodyCached && cached.content.hasImage()) {
                final String url = cached.content.imageUrls.get(0);
                final String imageKey = thumbnailKey(p, mode, url);
                known = thumbnails.get(imageKey);
                if (known == null) requestThumbnail(imageKey, p, mode, url, token);
            }
            int viewType = known == null ? TYPE_LIST : ("card".equals(mode) ? TYPE_CARD : TYPE_MAGAZINE);
            View row = reused;
            RowHolder holder;
            if (row != null && row.getTag() instanceof RowHolder
                    && ((RowHolder) row.getTag()).viewType == viewType) {
                holder = (RowHolder) row.getTag();
            } else {
                int layout = viewType == TYPE_CARD
                        ? R.layout.reader_item_article_card
                        : viewType == TYPE_MAGAZINE
                                ? R.layout.reader_item_article_magazine
                                : R.layout.reader_item_article_list;
                row = activity.getLayoutInflater().inflate(layout, parent != null ? parent : list, false);
                holder = new RowHolder(row, viewType);
                row.setTag(holder);
            }
            bindRow(holder, cached, known, normalTypeface, boldTypeface);
            return row;
        }
    }

    private void bindRow(RowHolder holder, CachedNotice cached, Bitmap bitmap, Typeface normal, Typeface bold) {
        holder.title.setText(cached.content.title);
        holder.title.setTextColor(cached.read ? MUTED : INK);
        holder.title.setTypeface(cached.read ? normal : bold);
        String snippet = summarySnippets.get(cached.content.key);
        if (holder.summary != null) {
            holder.summary.setVisibility(snippet == null || snippet.isEmpty() ? View.GONE : View.VISIBLE);
            holder.summary.setText(snippet == null ? "" : "AI · " + snippet);
        }
        String why = recommendationReasons.get(cached.content.key);
        String topics = topicLabels.get(cached.content.key);
        String personal = tagText(cached.tags);
        String explanation = (why == null ? (topics == null ? "" : topics) : why) + personal;
        if (holder.reason != null) {
            holder.reason.setVisibility(explanation.isEmpty() ? View.GONE : View.VISIBLE);
            holder.reason.setText(explanation);
        }
        if (holder.origin != null) {
            holder.origin.setText(CampusPortalParser.SOURCE.equals(cached.content.key.source) ? "校内通知" : "订阅");
        }
        if (holder.published != null) {
            holder.published.setText(ReaderActivity.date(cached.content.publishedAtMillis));
        }
        if (holder.star != null) {
            holder.star.setVisibility(cached.later ? View.VISIBLE : View.GONE);
        }
        if (holder.readIcon != null) {
            holder.readIcon.setVisibility(cached.read ? View.GONE : View.VISIBLE);
        }
        if (holder.image != null) {
            holder.image.setImageBitmap(bitmap);
        }
        holder.root.setContentDescription(cached.content.title + "，"
                + ReaderActivity.date(cached.content.publishedAtMillis)
                + (cached.read ? "，已读" : "，未读")
                + (cached.later ? "，稍后读" : "")
                + personal);
        // Long press opens a read-only preview with the same reading-state actions.
    }

    private static String tagText(List<NoticeTag> tags) {
        StringBuilder b = new StringBuilder();
        for (NoticeTag tag : tags) b.append("   #").append(tag.name);
        return b.toString();
    }

    private EditText input(LinearLayout page, String label, String value) {
        page.addView(text(label, 15, INK));
        EditText edit = new EditText(activity);
        edit.setText(value);
        edit.setSingleLine(false);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        page.addView(edit);
        return edit;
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


}
