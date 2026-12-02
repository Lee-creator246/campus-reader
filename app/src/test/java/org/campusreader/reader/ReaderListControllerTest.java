package org.campusreader.reader;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HeaderViewListAdapter;
import android.widget.ImageView;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toolbar;
import org.campusreader.config.CampusSite;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.portal.CampusPortalParser;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlertDialog;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Synthetic regression tests for extracted ReaderListController behavior. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = AiUiTest.ShortPathApplication.class, qualifiers = "w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class ReaderListControllerTest {
    private AiUiTest.ShortPathApplication app;
    private String profile;

    @Before public void setup() throws Exception {
        app = (AiUiTest.ShortPathApplication) RuntimeEnvironment.getApplication();
        app.getSharedPreferences("portal-account", 0).edit().clear().commit();
        app.getSharedPreferences("reader-local", 0).edit().clear().commit();
        new ReaderPreferences(app).setBackgroundEnabled(false);
        new ReaderPreferences(app).setRefreshOnOpen(false);
        CampusSite.install(CampusSite.create(
                "example.org",
                "https://vpn.example.org",
                "http://portal.example.org/list",
                "https://login.example.org/login"));
        app.getSharedPreferences("portal-account", 0)
                .edit()
                .putString("account:" + CampusSite.scopeId(), "synthetic-student")
                .commit();
        profile = PortalAccess.currentProfile(app);
        PreferenceProfile.skip(app, profile);
        long now = System.currentTimeMillis();
        NoticeKey examKey = CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "list-exam-1");
        NoticeKey awardKey = CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "list-award-2");
        NoticeKey dormKey = CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "list-dorm-3");
        try (CampusNoticeStore store = CampusNoticeStore.forProfile(app, profile)) {
            store.upsert(Arrays.asList(
                    new CampusNotice(
                            examKey,
                            "关于期末考试安排的通知",
                            now - 1000L,
                            "<p>请查看选课与考试时间。</p>",
                            "http://portal.example.org/info/exam-1",
                            Collections.emptyList(),
                            Collections.emptyList()),
                    new CampusNotice(
                            awardKey,
                            "关于奖学金评选的通知",
                            now - 2000L,
                            "<p>请符合条件的同学按时申报资助。</p>",
                            "http://portal.example.org/info/award-2",
                            Collections.emptyList(),
                            Collections.emptyList()),
                    new CampusNotice(
                            dormKey,
                            "关于后勤宿舍维修的通知",
                            now - 3000L,
                            "<p>本周六宿舍区例行检修。</p>",
                            "http://portal.example.org/info/dorm-3",
                            Collections.emptyList(),
                            Collections.emptyList())),
                    now);
            store.setRead(awardKey, true);
            store.setLater(awardKey, true);
            store.setRead(dormKey, true);
        }
    }

    @After public void teardown() {
        PortalAccess.invalidate();
        CampusSite.clear();
        app.dispose();
    }

    private static void drain(ReaderActivity activity) throws Exception {
        Field worker = ReaderActivity.class.getDeclaredField("worker");
        worker.setAccessible(true);
        for (int i = 0; i < 4; i++) {
            ((ExecutorService) worker.get(activity)).submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static int rowCount(ReaderActivity activity) throws Exception {
        Field listField = ReaderActivity.class.getDeclaredField("list");
        listField.setAccessible(true);
        ListView list = (ListView) listField.get(activity);
        return list.getAdapter().getCount() - list.getFooterViewsCount();
    }

    private static TextView findTextView(View view, String exactText) {
        if (view instanceof TextView && exactText.equals(((TextView) view).getText().toString())) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findTextView(group.getChildAt(i), exactText);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View findByDescription(View view, String description) {
        if (description.equals(view.getContentDescription())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByDescription(group.getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static EditText findFirstEditText(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = findFirstEditText(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static EditText findEditTextWithHint(View view, String hint) {
        if (view instanceof EditText && hint.equals(String.valueOf(((EditText) view).getHint()))) {
            return (EditText) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = findEditTextWithHint(group.getChildAt(i), hint);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void clickTab(ReaderActivity activity, String label) throws Exception {
        View root = activity.findViewById(android.R.id.content);
        TextView tab = findTextView(root, label);
        assertNotNull("Expected tab: " + label, tab);
        tab.performClick();
        drain(activity);
    }

    @Test public void homeTabsAndTopicQuickTagsFilterList() throws Exception {
        ActivityController<ReaderActivity> controller = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = controller.get();
        drain(activity);

        assertTrue(activity.recommended);
        assertEquals(0, activity.filter);
        assertEquals(3, rowCount(activity));

        clickTab(activity, "最新");
        assertFalse(activity.recommended);
        assertEquals(0, activity.filter);
        assertEquals(3, rowCount(activity));

        clickTab(activity, "未读");
        assertFalse(activity.recommended);
        assertEquals(1, activity.filter);
        assertEquals(1, rowCount(activity));

        clickTab(activity, "稍后读");
        assertFalse(activity.recommended);
        assertEquals(2, activity.filter);
        assertEquals(1, rowCount(activity));

        clickTab(activity, "为你推荐");
        assertTrue(activity.recommended);
        assertEquals(0, activity.filter);
        assertEquals(3, rowCount(activity));

        clickTab(activity, "教学教务");
        assertEquals("教学教务", activity.selectedTopic);
        assertEquals(1, rowCount(activity));

        clickTab(activity, "全部标签");
        assertEquals("", activity.selectedTopic);
        assertEquals(3, rowCount(activity));

        controller.pause().stop().destroy();
    }

    @Test public void inlineSearchAndFilterDialogFilterAndReset() throws Exception {
        ActivityController<ReaderActivity> controller = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = controller.get();
        drain(activity);

        Toolbar toolbar = activity.findViewById(R.id.reader_toolbar);
        assertNotNull(toolbar);
        toolbar.getMenu().performIdentifierAction(2, 0);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        View root = activity.findViewById(android.R.id.content);
        EditText searchInput = findEditTextWithHint(root, "搜索标题及缓存正文");
        assertNotNull(searchInput);
        assertEquals(View.VISIBLE, ((View) searchInput.getParent()).getVisibility());

        searchInput.setText("奖学金");
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
        drain(activity);
        assertEquals("奖学金", activity.libraryFilter.search);
        assertEquals(1, rowCount(activity));

        View closeSearch = findByDescription(root, "清空并收起搜索");
        assertNotNull(closeSearch);
        closeSearch.performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
        drain(activity);
        assertEquals(View.GONE, ((View) searchInput.getParent()).getVisibility());
        assertEquals(3, rowCount(activity));

        // Open "更多标签" -> "搜索与筛选" dialog, apply keyword filter, then clear it.
        clickTab(activity, "更多标签");
        AlertDialog filterDialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(filterDialog);
        View dialogRoot = filterDialog.findViewById(android.R.id.content);
        assertNotNull(findTextView(dialogRoot, "关键词搜索（标题及仍缓存的正文）"));
        EditText dialogSearch = findFirstEditText(dialogRoot);
        assertNotNull(dialogSearch);
        dialogSearch.setText("宿舍");
        filterDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        drain(activity);
        assertEquals("宿舍", activity.libraryFilter.search);
        assertEquals(1, rowCount(activity));

        clickTab(activity, "更多标签");
        AlertDialog resetDialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(resetDialog);
        resetDialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        drain(activity);
        assertEquals("", activity.libraryFilter.search);
        assertEquals(3, rowCount(activity));

        controller.pause().stop().destroy();
    }

    @Test public void readingOptionsSwitchBetweenListMagazineAndCardViews() throws Exception {
        ActivityController<ReaderActivity> controller = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = controller.get();
        drain(activity);

        SharedPreferences prefs = app.getSharedPreferences("reader-local", 0);
        int[] buttonIds = {R.id.reader_list_button, R.id.reader_card_button, R.id.reader_magazine_button};
        String[] expectedModes = {"list", "card", "magazine"};
        boolean[] expectedCardFlags = {false, true, false};

        for (int i = 0; i < buttonIds.length; i++) {
            Toolbar toolbar = activity.findViewById(R.id.reader_toolbar);
            assertNotNull(toolbar);
            toolbar.getMenu().performIdentifierAction(1, 0);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            PopupWindow popup = Shadows.shadowOf(app).getLatestPopupWindow();
            assertNotNull(popup);
            assertTrue(popup.isShowing());
            View choice = popup.getContentView().findViewById(buttonIds[i]);
            assertNotNull(choice);
            choice.performClick();
            drain(activity);

            assertEquals(expectedModes[i], activity.viewMode);
            assertEquals(expectedModes[i], prefs.getString("reader-view-mode", ""));
            assertEquals(expectedCardFlags[i], prefs.getBoolean("reader-card-style", false));
            assertEquals(3, rowCount(activity));
            Field listField = ReaderActivity.class.getDeclaredField("list");
            listField.setAccessible(true);
            ListView list = (ListView) listField.get(activity);
            assertNotNull(list.getAdapter().getView(0, null, list));
        }

        controller.pause().stop().destroy();
    }

    @Test public void adapterReusesConvertViewAndRebindsAcrossViewModes() throws Exception {
        long now = System.currentTimeMillis();
        String imgA = "http://portal.example.org/img/a.png";
        String imgB = "http://portal.example.org/img/b.png";
        try (CampusNoticeStore store = CampusNoticeStore.forProfile(app, profile)) {
            store.upsert(Arrays.asList(
                    new CampusNotice(
                            CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "img-notice-1"),
                            "带图通知一",
                            now + 2000L,
                            "<p>带图正文一</p>",
                            "http://portal.example.org/info/img-1",
                            Collections.singletonList(imgA),
                            Collections.emptyList()),
                    new CampusNotice(
                            CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "img-notice-2"),
                            "带图通知二",
                            now + 1000L,
                            "<p>带图正文二</p>",
                            "http://portal.example.org/info/img-2",
                            Collections.singletonList(imgB),
                            Collections.emptyList())),
                    now);
            store.setRead(CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "img-notice-2"), true);
            store.setLater(CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "img-notice-2"), true);
        }

        ActivityController<ReaderActivity> controller = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = controller.get();
        drain(activity);

        // Switch to "最新" so order is strictly deterministic by published_ms DESC.
        clickTab(activity, "最新");

        Field listField = ReaderActivity.class.getDeclaredField("list");
        listField.setAccessible(true);
        Field thumbsField = ReaderListController.class.getDeclaredField("thumbnails");
        thumbsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        LruCache<String, Bitmap> thumbs = (LruCache<String, Bitmap>) thumbsField.get(activity.listController);

        // 1. In "list" mode, convertView is reused and bound read/later/title state updates cleanly.
        activity.listController.setViewMode("list");
        drain(activity);
        ListView list = (ListView) listField.get(activity);
        ListAdapter wrapped = ((HeaderViewListAdapter) list.getAdapter()).getWrappedAdapter();
        assertEquals(3, wrapped.getViewTypeCount());
        assertEquals(0, wrapped.getItemViewType(0));
        View row0 = wrapped.getView(0, null, list);
        assertEquals("带图通知一", ((TextView) row0.findViewById(R.id.reader_content_txt)).getText().toString());
        assertEquals(ReaderUi.INK, ((TextView) row0.findViewById(R.id.reader_content_txt)).getCurrentTextColor());
        assertEquals(View.GONE, row0.findViewById(R.id.reader_image_star_lg).getVisibility());

        View reusedRow1 = wrapped.getView(1, row0, list);
        assertSame(row0, reusedRow1);
        assertEquals("带图通知二", ((TextView) reusedRow1.findViewById(R.id.reader_content_txt)).getText().toString());
        assertEquals(ReaderUi.MUTED, ((TextView) reusedRow1.findViewById(R.id.reader_content_txt)).getCurrentTextColor());
        assertEquals(View.VISIBLE, reusedRow1.findViewById(R.id.reader_image_star_lg).getVisibility());

        // 2. In "magazine" and "card" modes with cached bitmaps, same-type convertView is reused and mismatched type re-inflates.
        Bitmap bmpA = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        Bitmap bmpB = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        thumbs.put(profile + "|magazine|" + imgA, bmpA);
        thumbs.put(profile + "|magazine|" + imgB, bmpB);
        thumbs.put(profile + "|card|" + imgA, bmpA);
        thumbs.put(profile + "|card|" + imgB, bmpB);

        activity.listController.setViewMode("magazine");
        drain(activity);
        list = (ListView) listField.get(activity);
        wrapped = ((HeaderViewListAdapter) list.getAdapter()).getWrappedAdapter();
        assertEquals(1, wrapped.getItemViewType(0));
        assertEquals(1, wrapped.getItemViewType(1));
        assertEquals(0, wrapped.getItemViewType(2));
        View mag0 = wrapped.getView(0, null, list);
        assertNotNull(mag0.findViewById(R.id.reader_photo_preview));
        View mag1 = wrapped.getView(1, mag0, list);
        assertSame(mag0, mag1);
        assertEquals("带图通知二", ((TextView) mag1.findViewById(R.id.reader_content_txt)).getText().toString());
        assertNotNull(((ImageView) mag1.findViewById(R.id.reader_photo_preview)).getDrawable());

        activity.listController.setViewMode("card");
        drain(activity);
        list = (ListView) listField.get(activity);
        wrapped = ((HeaderViewListAdapter) list.getAdapter()).getWrappedAdapter();
        assertEquals(2, wrapped.getItemViewType(0));
        assertEquals(2, wrapped.getItemViewType(1));
        View card0 = wrapped.getView(0, row0, list);
        assertNotSame(row0, card0);
        assertNotNull(card0.findViewById(R.id.reader_photo_preview));
        View card1 = wrapped.getView(1, card0, list);
        assertSame(card0, card1);
        assertEquals("带图通知二", ((TextView) card1.findViewById(R.id.reader_content_txt)).getText().toString());

        controller.pause().stop().destroy();
    }

    @Test public void readingActionsIncludeForceBodyRefreshForCampusSource() throws Exception {
        ActivityController<ReaderActivity> controller = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = controller.get();
        drain(activity);

        Toolbar toolbar = activity.findViewById(R.id.reader_toolbar);
        assertNotNull(toolbar);
        toolbar.getMenu().performIdentifierAction(1, 0);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        PopupWindow popup = Shadows.shadowOf(app).getLatestPopupWindow();
        assertNotNull(popup);
        popup.getContentView().findViewById(R.id.reader_item_settings).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        ListView items = dialog.getListView();
        assertEquals(5, items.getCount());
        assertEquals("刷新通知", items.getItemAtPosition(0));
        assertEquals("强制重新获取本页正文", items.getItemAtPosition(1));
        dialog.dismiss();

        controller.pause().stop().destroy();
    }
}
