package org.campusreader.reader;

import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.ListView;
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
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Synthetic tests for ReaderActivity configuration-change state saving and restoration. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = AiUiTest.ShortPathApplication.class, qualifiers = "w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class ReaderStateRestorationTest {
    private AiUiTest.ShortPathApplication app;
    private String profile;
    private final List<NoticeKey> keys = new ArrayList<>();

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
                .putString("account:" + CampusSite.scopeId(), "synthetic-student-a")
                .commit();
        profile = PortalAccess.currentProfile(app);
        PreferenceProfile.skip(app, profile);
        long now = System.currentTimeMillis();
        keys.clear();
        List<CampusNotice> notices = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            NoticeKey key = CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "state-notice-" + i);
            keys.add(key);
            String title = i == 3 ? "关于期末考试安排的通知" : "校园常规通知 " + i;
            notices.add(new CampusNotice(
                    key,
                    title,
                    now - i * 1000L,
                    "<p>合成测试正文 " + i + "</p>",
                    "http://portal.example.org/info/state-" + i,
                    Collections.emptyList(),
                    Collections.emptyList()));
        }
        try (CampusNoticeStore store = CampusNoticeStore.forProfile(app, profile)) {
            store.upsert(notices, now);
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

    private static WebView findWebView(View view) {
        if (view instanceof WebView) return (WebView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView found = findWebView(group.getChildAt(i));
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

    @Test public void recreationWhileViewingDetailRestoresSameNoticeAndListPositionOnBack() throws Exception {
        ActivityController<ReaderActivity> first = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = first.get();
        drain(activity);

        // Switch to "最新" tab, set scroll position to item 3, then open item 3.
        TextView latestTab = findTextView(activity.findViewById(android.R.id.content), "最新");
        assertNotNull(latestTab);
        latestTab.performClick();
        drain(activity);

        Field listField = ReaderActivity.class.getDeclaredField("list");
        listField.setAccessible(true);
        ListView list = (ListView) listField.get(activity);
        list.setSelectionFromTop(3, -24);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        list.measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY));
        list.layout(0, 0, 360, 300);
        int expectedPos = list.getFirstVisiblePosition();
        assertEquals(3, expectedPos);

        NoticeKey targetKey = keys.get(3);
        list.getOnItemClickListener().onItemClick(list, null, 3, 3);
        drain(activity);
        assertTrue(activity.detailVisible);
        assertEquals(targetKey, activity.detailView.currentKey());

        // Simulate configuration change (rotation / dark mode toggle).
        Bundle saved = new Bundle();
        first.pause().saveInstanceState(saved).stop().destroy();

        ActivityController<ReaderActivity> recreated = Robolectric.buildActivity(ReaderActivity.class)
                .create(saved).start().resume().visible();
        ReaderActivity next = recreated.get();
        drain(next);

        assertTrue(next.detailVisible);
        assertEquals(targetKey, next.detailView.currentKey());
        assertNotNull(findWebView(next.findViewById(android.R.id.content)));
        assertFalse(next.recommended);

        // Return to list and verify saved list position and tab survived recreation.
        View back = findByDescription(next.findViewById(android.R.id.content), "返回通知列表");
        assertNotNull(back);
        back.performClick();
        drain(next);

        assertFalse(next.detailVisible);
        assertNull(next.detailView.currentKey());
        assertFalse(next.recommended);
        Field savedPosField = ReaderListController.class.getDeclaredField("savedListPosition");
        savedPosField.setAccessible(true);
        assertEquals(expectedPos, savedPosField.getInt(next.listController));

        recreated.pause().stop().destroy();
    }

    @Test public void recreationOnListRestoresTabTopicAndSearchDraft() throws Exception {
        ActivityController<ReaderActivity> first = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = first.get();
        drain(activity);

        TextView unreadTab = findTextView(activity.findViewById(android.R.id.content), "未读");
        assertNotNull(unreadTab);
        unreadTab.performClick();
        drain(activity);

        TextView topicTab = findTextView(activity.findViewById(android.R.id.content), "教学教务");
        assertNotNull(topicTab);
        topicTab.performClick();
        drain(activity);

        Toolbar toolbar = activity.findViewById(R.id.reader_toolbar);
        toolbar.getMenu().performIdentifierAction(2, 0);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        EditText searchInput = findEditTextWithHint(activity.findViewById(android.R.id.content), "搜索标题及缓存正文");
        assertNotNull(searchInput);
        // Intentionally save before the 250ms debounce fires to verify live draft preservation.
        searchInput.setText("考试");

        Bundle saved = new Bundle();
        first.pause().saveInstanceState(saved).stop().destroy();

        ActivityController<ReaderActivity> recreated = Robolectric.buildActivity(ReaderActivity.class)
                .create(saved).start().resume().visible();
        ReaderActivity next = recreated.get();
        drain(next);

        assertFalse(next.detailVisible);
        assertEquals(1, next.filter);
        assertFalse(next.recommended);
        assertEquals("教学教务", next.selectedTopic);
        assertEquals("考试", next.libraryFilter.search);
        EditText restoredInput = findEditTextWithHint(next.findViewById(android.R.id.content), "搜索标题及缓存正文");
        assertNotNull(restoredInput);
        assertEquals(View.VISIBLE, ((View) restoredInput.getParent()).getVisibility());
        assertEquals("考试", restoredInput.getText().toString());

        Field listField = ReaderActivity.class.getDeclaredField("list");
        listField.setAccessible(true);
        ListView restoredList = (ListView) listField.get(next);
        assertEquals(1, restoredList.getAdapter().getCount() - restoredList.getFooterViewsCount());

        recreated.pause().stop().destroy();
    }

    @Test public void recreationIgnoresSavedStateFromDifferentProfile() throws Exception {
        ActivityController<ReaderActivity> first = Robolectric.buildActivity(ReaderActivity.class).setup();
        ReaderActivity activity = first.get();
        drain(activity);

        Field listField = ReaderActivity.class.getDeclaredField("list");
        listField.setAccessible(true);
        ListView list = (ListView) listField.get(activity);
        list.getOnItemClickListener().onItemClick(list, null, 0, 0);
        drain(activity);
        assertTrue(activity.detailVisible);

        Bundle saved = new Bundle();
        first.pause().saveInstanceState(saved).stop().destroy();

        // Switch account before recreating ReaderActivity with the stale bundle.
        app.getSharedPreferences("portal-account", 0)
                .edit()
                .putString("account:" + CampusSite.scopeId(), "synthetic-student-b")
                .commit();
        String profileB = PortalAccess.currentProfile(app);
        PreferenceProfile.skip(app, profileB);

        ActivityController<ReaderActivity> recreated = Robolectric.buildActivity(ReaderActivity.class)
                .create(saved).start().resume().visible();
        ReaderActivity next = recreated.get();
        drain(next);

        assertEquals(profileB, next.profile);
        assertFalse(next.detailVisible);
        assertNull(next.detailView.currentKey());

        recreated.pause().stop().destroy();
    }
}
