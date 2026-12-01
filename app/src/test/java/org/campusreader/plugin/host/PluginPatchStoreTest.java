package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeTag;
import org.campusreader.plugin.BridgeError;
import org.campusreader.plugin.IdempotencyKey;
import org.campusreader.plugin.IdempotencyKey.Operation;
import org.campusreader.plugin.InfoItem;
import org.campusreader.plugin.InfoPatch;
import org.campusreader.plugin.PatchOutcome;
import org.campusreader.plugin.PluginProducer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * StorePatchSink verdicts (BCPP D-01): evidence-bound patches are applied only when the
 * idempotency key matches the current content revision, results are recorded exactly once
 * per key, and non-tag suggestions are recorded without being materialized (D-04).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PluginPatchStoreTest {

    private static String hex64(char c) {
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < 64; i++) hex.append(c);
        return hex.toString();
    }

    private static CampusNoticeStore seededStore(Context context) {
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        NoticeKey key = CampusNoticeStore.summaryKey("rss:feed1", "id:a1");
        CampusNotice notice = new CampusNotice(
                key,
                "关于2026年寒假放假安排的通知",
                1700000000000L,
                "<p>奖学金申请通知正文</p>",
                "https://example.com/a",
                new ArrayList<String>(),
                new ArrayList<CampusNotice.Attachment>());
        store.upsert(Collections.singletonList(notice), 1700000001000L);
        return store;
    }

    private static InfoPatch.Builder patch(String key, String quote, String tag) {
        return InfoPatch.builder()
                .schemaVersion(1)
                .target(new InfoPatch.Target("rss:feed1", "id:a1"))
                .producer(new PluginProducer("test-tagger", "1.0.0"))
                .generatedAtMs(1700000002000L)
                .idempotencyKey(key)
                .evidence(Collections.singletonList(new InfoPatch.Evidence("title", quote, "priority keyword match")))
                .patch(new InfoPatch.PatchBody(Collections.singletonList(tag), null, null, null, null, null));
    }

    @Test
    public void acceptedPatchAppliesTagsExactlyOnce() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = seededStore(context);
        try {
            StoreNotices notices = new StoreNotices(store);
            StorePatchSink sink = new StorePatchSink(store, notices, "test-tagger");
            long revision = store.revisionOf(CampusNoticeStore.summaryKey("rss:feed1", "id:a1"));
            String key = IdempotencyKey.build("test-tagger", Operation.TAG, "rss:feed1", "id:a1", revision);

            InfoItem item = notices.get("rss:feed1", "id:a1");
            assertNotNull(item);
            InfoPatch request = patch(key, "寒假", "寒假").build();
            assertTrue(request.evidenceConsistentWith(item));

            assertEquals(PatchOutcome.ACCEPTED, sink.submit(request));
            NoticeTag[] tags = store.tags(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")).toArray(new NoticeTag[0]);
            assertEquals(1, tags.length);
            assertEquals("寒假", tags[0].name);

            // Same key + same content hash -> duplicate, no second application.
            assertEquals(PatchOutcome.DUPLICATE, sink.submit(request));
            assertEquals(1, store.tags(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")).size());
        } finally {
            store.close();
            context.dispose();
        }
    }

    @Test
    public void staleRevisionIsRejectedWithStaleTarget() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = seededStore(context);
        try {
            StoreNotices notices = new StoreNotices(store);
            StorePatchSink sink = new StorePatchSink(store, notices, "test-tagger");
            long revision = store.revisionOf(CampusNoticeStore.summaryKey("rss:feed1", "id:a1"));
            String key = IdempotencyKey.build("test-tagger", Operation.TAG, "rss:feed1", "id:a1", revision - 1);

            try {
                sink.submit(patch(key, "寒假", "寒假").build());
                fail("stale target must be rejected");
            } catch (PluginBridgeException expected) {
                assertEquals(BridgeError.Code.STALE_TARGET, expected.error().code);
            }
        } finally {
            store.close();
            context.dispose();
        }
    }

    @Test
    public void evidenceOutsideOriginalTextIsPolicyDenied() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = seededStore(context);
        try {
            StoreNotices notices = new StoreNotices(store);
            StorePatchSink sink = new StorePatchSink(store, notices, "test-tagger");
            long revision = store.revisionOf(CampusNoticeStore.summaryKey("rss:feed1", "id:a1"));
            String key = IdempotencyKey.build("test-tagger", Operation.TAG, "rss:feed1", "id:a1", revision);

            InfoPatch forged = patch(key, "伪造", "伪造").build();
            try {
                sink.submit(forged);
                fail("forged evidence must be rejected");
            } catch (PluginBridgeException expected) {
                assertEquals(BridgeError.Code.POLICY_DENIED, expected.error().code);
            }
        } finally {
            store.close();
            context.dispose();
        }
    }

    @Test
    public void unknownNoticeIsUnavailable() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        try {
            StoreNotices notices = new StoreNotices(store);
            StorePatchSink sink = new StorePatchSink(store, notices, "test-tagger");
            String key = IdempotencyKey.build("test-tagger", Operation.TAG, "rss:gone", "id:x", 5L);

            try {
                sink.submit(patch(key, "寒假", "寒假").build());
                fail("unknown notice must be unavailable");
            } catch (PluginBridgeException expected) {
                assertEquals(BridgeError.Code.UNAVAILABLE, expected.error().code);
            }
        } finally {
            store.close();
            context.dispose();
        }
    }

    @Test
    public void sameKeyWithDifferentContentReplacesStoredResult() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        try {
            long now = 1700000003000L;
            String key = IdempotencyKey.build("test-tagger", Operation.TAG, "rss:feed1", "id:a1", 9L);
            String first = "{\"patch\":{\"tagsAdd\":[\"寒假\"]}}";
            String second = "{\"patch\":{\"tagsAdd\":[\"奖学金\"]}}";
            assertEquals(CampusNoticeStore.PluginSave.ACCEPTED,
                    store.savePluginResult(key, "test-tagger", "rss:feed1", "id:a1", 9L, hex64('a'), first, now));
            assertEquals(CampusNoticeStore.PluginSave.REPLACED,
                    store.savePluginResult(key, "test-tagger", "rss:feed1", "id:a1", 9L, hex64('b'), second, now + 1));
            assertEquals(CampusNoticeStore.PluginSave.DUPLICATE,
                    store.savePluginResult(key, "test-tagger", "rss:feed1", "id:a1", 9L, hex64('b'), second, now + 2));
            CampusNoticeStore.PluginResultRow row = store.findPluginResult(key);
            assertNotNull(row);
            assertEquals(hex64('b'), row.resultHash);
            assertEquals("REPLACED", row.outcome);
        } finally {
            store.close();
            context.dispose();
        }
    }

    @Test
    public void scheduleProposalIsRecordedButNeverMaterialized() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = seededStore(context);
        try {
            StoreNotices notices = new StoreNotices(store);
            StorePatchSink sink = new StorePatchSink(store, notices, "test-planner");
            long revision = store.revisionOf(CampusNoticeStore.summaryKey("rss:feed1", "id:a1"));
            String key = IdempotencyKey.build("test-planner", Operation.SCHEDULE, "rss:feed1", "id:a1", revision);

            InfoPatch proposal = InfoPatch.builder()
                    .schemaVersion(1)
                    .target(new InfoPatch.Target("rss:feed1", "id:a1"))
                    .producer(new PluginProducer("test-planner", "1.0.0"))
                    .generatedAtMs(1700000004000L)
                    .idempotencyKey(key)
                    .evidence(Collections.singletonList(new InfoPatch.Evidence("title", "放假安排", "deadline phrase")))
                    .patch(new InfoPatch.PatchBody(null, null, null,
                            new InfoPatch.ScheduleProposal("寒假安排评审", 1700064000000L, false, null), null, null))
                    .build();
            assertEquals(PatchOutcome.ACCEPTED, sink.submit(proposal));

            // D-04: read/later state untouched, no calendar side effects — only the stored record.
            InfoItem item = notices.get("rss:feed1", "id:a1");
            assertFalse(item.flags.isRead);
            assertFalse(item.flags.isLater);
            assertNotNull(store.findPluginResult(key));
        } finally {
            store.close();
            context.dispose();
        }
    }
}
