package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeTag;
import org.campusreader.notices.SummaryInput;
import org.campusreader.plugin.BuiltinPlugin;
import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.IdempotencyKey;
import org.campusreader.plugin.IdempotencyKey.Operation;
import org.campusreader.plugin.PluginContext;
import org.campusreader.plugin.PluginEventType;
import org.campusreader.plugin.PluginProducer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end dogfooding: KeywordRules priority terms flow through the BCPP event pipeline
 * (notice.new -> builtin-keyword-tagger -> InfoPatch -> plugin_results + tags).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class BuiltinKeywordTaggerTest {

    private static final String RULES_WINTER = "{\"blockedEnabled\":false,\"blockedWords\":[],\"priorityEnabled\":true,\"priorityWords\":[\"寒假\"]}";
    private static final String RULES_BOTH = "{\"blockedEnabled\":false,\"blockedWords\":[],\"priorityEnabled\":true,\"priorityWords\":[\"寒假\",\"奖学金\"]}";

    private static void putRules(Context context, String json) {
        context.getSharedPreferences("keyword-rules", Context.MODE_PRIVATE)
                .edit().putString("rules:local", json).commit();
    }

    private static CampusNoticeStore seededStore(Context context) {
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        CampusNotice notice = new CampusNotice(
                CampusNoticeStore.summaryKey("rss:feed1", "id:a1"),
                "关于2026年寒假放假安排的通知",
                1700000000000L,
                "<p>奖学金申请通知正文</p>",
                "https://example.com/a",
                new ArrayList<String>(),
                new ArrayList<CampusNotice.Attachment>());
        store.upsert(Collections.singletonList(notice), 1700000001000L);
        return store;
    }

    private static EventEnvelope noticeNew(String dedupeKey) {
        Map<String, Object> payload = new HashMap<String, Object>();
        payload.put("source", "rss:feed1");
        payload.put("stableId", "id:a1");
        payload.put("revision", 7L);
        payload.put("title", "关于2026年寒假放假安排的通知");
        return EventEnvelope.builder()
                .eventId("event-" + dedupeKey)
                .type(PluginEventType.NOTICE_NEW)
                .occurredAtMs(1700000000000L)
                .producer(new PluginProducer(PluginProducer.PLATFORM_ID, "1.0.0"))
                .dedupeKey(dedupeKey)
                .payload(payload)
                .build();
    }

    private static String rulesDigest(Context context) {
        return SummaryInput.hash(org.campusreader.reader.KeywordRules.load(context, "local").fingerprint()).substring(0, 8);
    }

    @Test
    public void priorityWordsBecomeTagsThroughTheUnifiedContract() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        putRules(context, RULES_WINTER);
        CampusNoticeStore store = seededStore(context);
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            BuiltinKeywordTagger tagger = new BuiltinKeywordTagger(context, "local", store);
            assertTrue("the builtin plugin must validate against its own manifest", tagger.manifestValid());
            prefs.setEnabled(BuiltinKeywordTagger.ID, true);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(tagger), prefs);
            PluginContext ctx = dispatcher.contextFor(BuiltinKeywordTagger.ID);

            dispatcher.dispatchNow(noticeNew("tag-1"));

            NoticeTag[] tags = store.tags(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")).toArray(new NoticeTag[0]);
            assertEquals(1, tags.length);
            assertEquals("寒假", tags[0].name);

            // Second identical delivery: claim + idempotency key -> exactly one stored result.
            dispatcher.dispatchNow(noticeNew("tag-1"));
            assertEquals(1, store.tags(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")).size());
            String key1 = IdempotencyKey.build(BuiltinKeywordTagger.ID, Operation.TAG, "rss:feed1", "id:a1",
                    store.revisionOf(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")), rulesDigest(context));
            assertNotNull(store.findPluginResult(key1));
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }

    @Test
    public void changedRulesReDeriveUnderANewDigestSlot() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        putRules(context, RULES_WINTER);
        CampusNoticeStore store = seededStore(context);
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            BuiltinKeywordTagger tagger = new BuiltinKeywordTagger(context, "local", store);
            prefs.setEnabled(BuiltinKeywordTagger.ID, true);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(tagger), prefs);

            dispatcher.dispatchNow(noticeNew("tag-1"));
            String digest1 = rulesDigest(context);
            String key1 = IdempotencyKey.build(BuiltinKeywordTagger.ID, Operation.TAG, "rss:feed1", "id:a1",
                    store.revisionOf(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")), digest1);
            assertNotNull(store.findPluginResult(key1));

            // Rules change -> new digest slot -> re-derivation allowed under the new key (BCPP D-06).
            putRules(context, RULES_BOTH);
            dispatcher.dispatchNow(noticeNew("tag-2"));

            NoticeTag[] tags = store.tags(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")).toArray(new NoticeTag[0]);
            assertEquals(2, tags.length);
            String digest2 = rulesDigest(context);
            assertTrue("digest must track the rules fingerprint", !digest1.equals(digest2));
            String key2 = IdempotencyKey.build(BuiltinKeywordTagger.ID, Operation.TAG, "rss:feed1", "id:a1",
                    store.revisionOf(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")), digest2);
            assertNotNull(store.findPluginResult(key2));
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }

    @Test
    public void disabledTaggerLeavesNoticesUntouched() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        putRules(context, RULES_WINTER);
        CampusNoticeStore store = seededStore(context);
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            BuiltinKeywordTagger tagger = new BuiltinKeywordTagger(context, "local", store);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(tagger), prefs);

            dispatcher.dispatchNow(noticeNew("tag-off"));

            assertEquals(0, store.tags(CampusNoticeStore.summaryKey("rss:feed1", "id:a1")).size());
            assertNull(store.pluginState(BuiltinKeywordTagger.ID, "anything"));
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }
}
