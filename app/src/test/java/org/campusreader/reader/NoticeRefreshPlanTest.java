package org.campusreader.reader;

import android.app.Application;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeTag;
import org.campusreader.notices.RetentionPolicy;
import org.campusreader.notices.SummaryInput;
import org.campusreader.portal.CampusPortalParser;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** End-to-end persistence checks for NoticeRefreshPlan with CampusNoticeStore. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class, manifest = Config.NONE)
public class NoticeRefreshPlanTest {
    private static final String CONFIG_HASH = SummaryInput.hash("synthetic-refresh-config");
    private DatabaseTestContext context;
    private CampusNoticeStore store;
    private NoticeKey key;

    @Before public void setup() throws Exception {
        context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        store = CampusNoticeStore.forProfile(context, "refresh-" + UUID.randomUUID());
        store.setRetentionPolicy(new RetentionPolicy(300, 20L << 20, -1));
        key = CampusNoticeStore.summaryKey(CampusPortalParser.SOURCE, "id:101");
    }

    @After public void teardown() {
        if (context != null) context.dispose();
    }

    private CampusNotice summary(String title, long publishedMs) {
        return new CampusNotice(key, title, publishedMs, "", "http://portal.example.org/xntz_content.jsp?id=101",
                Collections.emptyList(), Collections.emptyList());
    }

    private CampusNotice detail(String title, long publishedMs, String html) {
        return new CampusNotice(
                key, title, publishedMs, html, "http://portal.example.org/xntz_content.jsp?id=101",
                Collections.singletonList("http://portal.example.org/img/1.png"),
                Collections.singletonList(new CampusNotice.Attachment("附件.pdf", "http://portal.example.org/dl/1", "application/pdf")));
    }

    private void applySync(CampusNotice listing, boolean force, NoticeRefreshPlan.Fetcher fetcher, long now) throws Exception {
        NoticeRefreshPlan.Content content = NoticeRefreshPlan.resolve(store.find(key), listing, force, fetcher);
        if (content.metadataOnly) {
            store.upsertMetadata(Collections.singletonList(content.notice), now);
        } else {
            store.upsert(Collections.singletonList(content.notice), now);
        }
    }

    @Test public void uncachedFetchesAndSameDateSkipsWhilePreservingBodyFlagsAndSummary() throws Exception {
        AtomicInteger detailFetches = new AtomicInteger();
        // 1. Uncached (first-seen) notice must fetch detail body.
        applySync(summary("合成通知", 1000L), false, () -> {
            detailFetches.incrementAndGet();
            return detail("合成通知", 1000L, "<p>第一版正文内容</p>");
        }, 100L);
        assertEquals(1, detailFetches.get());

        store.setRead(key, true);
        store.setLater(key, true);
        NoticeTag tag = store.createTag("重点关注");
        store.addTag(key, tag.id);
        SummaryInput input = store.summaryInput(key);
        assertNotNull(input);
        assertTrue(store.saveSummaryIfCurrent(key, input.contentHash, input.cacheGeneration, CONFIG_HASH, "{\"ok\":true}", 150L));
        assertEquals(1, store.summaryCount());

        // 2. Cached body with unchanged list date must skip detail request and preserve everything.
        applySync(summary("合成通知", 1000L), false, () -> {
            detailFetches.incrementAndGet();
            throw new AssertionError("Detail endpoint must not be called when cached and date unchanged");
        }, 200L);
        assertEquals(1, detailFetches.get());

        CachedNotice afterSkip = store.find(key);
        assertNotNull(afterSkip);
        assertTrue(afterSkip.bodyCached);
        assertEquals("<p>第一版正文内容</p>", afterSkip.content.bodyHtml);
        assertEquals(1, afterSkip.content.imageUrls.size());
        assertEquals(1, afterSkip.content.attachments.size());
        assertTrue(afterSkip.read);
        assertTrue(afterSkip.later);
        assertEquals(1, afterSkip.tags.size());
        assertEquals("重点关注", afterSkip.tags.get(0).name);
        assertEquals(200L, afterSkip.refreshedAtMillis);
        assertEquals(1, store.summaryCount());
    }

    @Test public void changedDateRefetchesBodyWhilePreservingReadingFlagsAndTags() throws Exception {
        AtomicInteger detailFetches = new AtomicInteger();
        applySync(summary("合成通知", 1000L), false, () -> {
            detailFetches.incrementAndGet();
            return detail("合成通知", 1000L, "<p>旧正文</p>");
        }, 100L);
        store.setRead(key, true);
        store.setLater(key, true);
        NoticeTag tag = store.createTag("重要");
        store.addTag(key, tag.id);

        // Date changed from 1000L to 2000L -> must refetch detail.
        applySync(summary("合成通知", 2000L), false, () -> {
            detailFetches.incrementAndGet();
            return detail("合成通知", 2000L, "<p>修订后的正文</p>");
        }, 300L);
        assertEquals(2, detailFetches.get());

        CachedNotice updated = store.find(key);
        assertTrue(updated.bodyCached);
        assertEquals(2000L, updated.content.publishedAtMillis);
        assertEquals("<p>修订后的正文</p>", updated.content.bodyHtml);
        assertTrue(updated.read);
        assertTrue(updated.later);
        assertEquals(1, updated.tags.size());
        assertEquals("重要", updated.tags.get(0).name);
    }

    @Test public void forceRefreshRefetchesUnchangedDateWhilePreservingReadingFlagsAndTags() throws Exception {
        AtomicInteger detailFetches = new AtomicInteger();
        applySync(summary("合成通知", 1000L), false, () -> {
            detailFetches.incrementAndGet();
            return detail("合成通知", 1000L, "<p>初次正文</p>");
        }, 100L);
        store.setRead(key, true);
        store.setLater(key, true);
        NoticeTag tag = store.createTag("必看");
        store.addTag(key, tag.id);

        // Same date, but forceBodyRefresh=true -> must refetch detail without resetting flags.
        applySync(summary("合成通知", 1000L), true, () -> {
            detailFetches.incrementAndGet();
            return detail("合成通知", 1000L, "<p>同日勘误后的正文</p>");
        }, 300L);
        assertEquals(2, detailFetches.get());

        CachedNotice forced = store.find(key);
        assertTrue(forced.bodyCached);
        assertEquals("<p>同日勘误后的正文</p>", forced.content.bodyHtml);
        assertTrue(forced.read);
        assertTrue(forced.later);
        assertEquals(1, forced.tags.size());
        assertEquals("必看", forced.tags.get(0).name);
    }

    @Test public void clearedBodyRefetchesForUnreadButStaysEvictedForUnprotectedRead() throws Exception {
        AtomicInteger detailFetches = new AtomicInteger();
        applySync(summary("合成通知", 1000L), false, () -> {
            detailFetches.incrementAndGet();
            return detail("合成通知", 1000L, "<p>正文</p>");
        }, 100L);

        // Clear body while unread -> next refresh must refetch because bodyCached=false.
        assertEquals(1, store.clearBodies());
        assertFalse(store.find(key).bodyCached);
        applySync(summary("合成通知", 1000L), false, () -> {
            detailFetches.incrementAndGet();
            return detail("合成通知", 1000L, "<p>重新取回的正文</p>");
        }, 200L);
        assertEquals(2, detailFetches.get());
        assertTrue(store.find(key).bodyCached);

        // Mark read (no later/tags) and clear read body -> must remain evicted on refresh.
        store.setRead(key, true);
        assertEquals(1, store.clearReadBodies());
        assertFalse(store.find(key).bodyCached);
        applySync(summary("合成通知", 1000L), false, () -> {
            detailFetches.incrementAndGet();
            throw new AssertionError("Evicted unprotected read body must not be resurrected");
        }, 300L);
        assertEquals(2, detailFetches.get());
        assertFalse(store.find(key).bodyCached);
        assertTrue(store.find(key).read);
    }
}
