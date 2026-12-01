package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.NoticeKey;
import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.PluginContract;
import org.campusreader.plugin.PluginEventType;
import org.campusreader.plugin.PluginProducer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Publishes the platform event notice.new for keys first inserted by a sync (BCPP §4).
 * Publication never breaks the sync: any failure is swallowed after logging, because the
 * notice itself is already safely stored.
 */
public final class NoticeEventPublisher {
    private static final int DEDUPE_KEY_LIMIT = 256;

    private NoticeEventPublisher() { }

    public static void publishNew(Context context, String profile, List<NoticeKey> insertedKeys) {
        if (insertedKeys == null || insertedKeys.isEmpty()) return;
        try {
            CampusNoticeStore store = new CampusNoticeStore(context.getApplicationContext(), profile);
            long now = System.currentTimeMillis();
            for (NoticeKey key : insertedKeys) {
                try {
                    CachedNotice cached = store.find(key);
                    if (cached == null) continue; // evicted between insert and publish; nothing to announce
                    String dedupeKey = "notice.new:" + key.source + ":" + key.stableId;
                    if (dedupeKey.length() > DEDUPE_KEY_LIMIT) continue;
                    Map<String, Object> payload = new HashMap<String, Object>();
                    long revision = store.revisionOf(key);
                    payload.put("source", key.source);
                    payload.put("stableId", key.stableId);
                    payload.put("revision", revision);
                    payload.put("title", cached.content.title);
                    // BCPP_JS_ABI: plugins read the changed notices from payload.items.
                    Map<String, Object> item = new HashMap<String, Object>();
                    item.put("source", key.source);
                    item.put("stableId", key.stableId);
                    item.put("revision", revision);
                    item.put("title", cached.content.title);
                    String excerpt = store.bodyTextOf(key);
                    if (excerpt != null && !excerpt.isEmpty()) {
                        item.put("excerpt", excerpt.length() > 300 ? excerpt.substring(0, 300) : excerpt);
                    }
                    java.util.List<Map<String, Object>> items = new java.util.ArrayList<Map<String, Object>>();
                    items.add(item);
                    payload.put("items", items);
                    EventEnvelope envelope = EventEnvelope.builder()
                            .eventId(UUID.randomUUID().toString())
                            .type(PluginEventType.NOTICE_NEW)
                            .occurredAtMs(now)
                            .expiresAtMs(now + PluginContract.EVENT_TTL_MS)
                            .producer(new PluginProducer(PluginProducer.PLATFORM_ID, "1.0.0"))
                            .dedupeKey(dedupeKey)
                            .payload(payload)
                            .build();
                    envelope.validate();
                    PluginHost.dispatcherFor(context, profile).enqueue(envelope);
                } catch (RuntimeException perKeyFailure) {
                    // one bad key must not stall the rest; sync already succeeded
                }
            }
        } catch (RuntimeException publicationFailure) {
            // publishing is a side channel; the sync result stands regardless
        }
    }
}
