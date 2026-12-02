package org.campusreader.reader;

import android.app.Application;
import android.widget.Button;
import android.widget.LinearLayout;
import org.campusreader.config.CampusSite;
import org.campusreader.config.Hashes;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.SummaryInput;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Synthetic tests for shared Hashes, Profiles, and ReaderUi helpers. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class, qualifiers = "w360dp-h800dp-mdpi")
public class SharedHelpersTest {
    @After public void teardown() {
        CampusSite.clear();
    }

    @Test public void hashesProducesConsistentLowercaseSha256HexAcrossCallers() {
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                Hashes.sha256Hex(""));
        assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Hashes.sha256Hex("abc"));
        String sample = "通知样本-2026";
        String expected = Hashes.sha256Hex(sample);
        assertEquals(64, expected.length());
        assertEquals(expected, SummaryInput.hash(sample));
        assertEquals(expected, RssParser.digest(sample));
        assertEquals(expected, NotificationHistory.digest(sample));

        NoticeKey key = CampusNoticeStore.summaryKey("campus", "n-1");
        assertEquals(
                Hashes.sha256Hex("local\0campus\0" + key.stableId),
                NoticeReminders.identity("local", key));

        CampusSite.install(CampusSite.create(
                "example.org",
                "https://vpn.example.org",
                "http://portal.example.org/list",
                "https://login.example.org/login"));
        assertEquals(
                "campus:" + Hashes.sha256Hex(CampusSite.scopeId() + "\0synthetic-student"),
                MediaSafety.readerProfile(" synthetic-student "));
    }

    @Test public void profilesValidateLocalAndCampusIdentifiersConsistently() {
        String campus = "campus:" + Hashes.sha256Hex("synthetic-account");
        assertTrue(Profiles.isValid("local"));
        assertFalse(Profiles.isCampus("local"));
        assertTrue(Profiles.isValid(campus));
        assertTrue(Profiles.isCampus(campus));
        assertEquals("local", Profiles.requireValid("local"));
        assertEquals(campus, Profiles.requireValid(campus));
        assertEquals(campus, Profiles.requireCampus(campus));

        String[] invalid = {
                null, "", "other", "../local", "campus:abc",
                "campus:" + Hashes.sha256Hex("x").toUpperCase(java.util.Locale.ROOT),
                campus + "0"
        };
        for (String bad : invalid) {
            assertFalse("Should reject: " + bad, Profiles.isValid(bad));
            assertFalse("Should reject campus: " + bad, Profiles.isCampus(bad));
            try {
                Profiles.requireValid(bad);
                fail("Expected IllegalArgumentException for " + bad);
            } catch (IllegalArgumentException expected) {}
        }
        try {
            Profiles.requireCampus("local");
            fail("Expected IllegalArgumentException for local");
        } catch (IllegalArgumentException expected) {}
    }

    @Test public void readerUiDpAndButtonsBuildConsistentControls() {
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(48, ReaderUi.dp(app, 48));

        int[] clicks = {0, 0, 0};
        Button flat = ReaderUi.button(app, "加载更多", v -> clicks[0]++);
        assertEquals("加载更多", flat.getText().toString());
        assertEquals(48, flat.getMinimumHeight());
        assertEquals(48, flat.getMinimumWidth());
        assertTrue(flat.isFocusable());
        flat.performClick();
        assertEquals(1, clicks[0]);

        Button standalone = ReaderUi.actionButton(app, "保存设置", () -> clicks[1]++);
        assertEquals("保存设置", standalone.getText().toString());
        assertEquals(48, standalone.getMinHeight());
        standalone.performClick();
        assertEquals(1, clicks[1]);

        LinearLayout page = new LinearLayout(app);
        Button added = ReaderUi.actionButton(page, "返回", () -> clicks[2]++);
        assertEquals(1, page.getChildCount());
        assertSame(added, page.getChildAt(0));
        added.performClick();
        assertEquals(1, clicks[2]);
    }
}
