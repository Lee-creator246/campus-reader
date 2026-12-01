package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CachedNotice;
import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.NoticeQuery;
import org.campusreader.notices.NoticeTag;
import org.campusreader.plugin.InfoItem;
import org.campusreader.plugin.InfoQuery;
import org.campusreader.plugin.PluginContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only projection of the per-account store onto BCPP Data v1 (PluginContext.Notices).
 * Single-notice reads carry the body when cached; list reads are metadata-only by design
 * (the protocol permits omitting heavy fields; callers fetch bodies one by one).
 */
final class StoreNotices implements PluginContext.Notices {
    private static final String FETCHED_BY = "platform:campus-notices";
    private static final int EXCERPT_CHARS = 300;

    private final CampusNoticeStore store;

    StoreNotices(CampusNoticeStore store) { this.store = store; }

    @Override public InfoItem get(String source, String stableId) {
        NoticeKey key = CampusNoticeStore.summaryKey(source, stableId);
        CachedNotice cached = store.find(key);
        if (cached == null) return null;
        return project(cached, true);
    }

    @Override public List<InfoItem> list(InfoQuery query) {
        if (query == null) throw new IllegalArgumentException("Missing query");
        int offset = decodeCursor(query.cursor);
        int limit = query.limit > 0 ? query.limit : 50;
        List<CachedNotice> collected = new ArrayList<CachedNotice>();
        List<String> sources = sourcesIn(query);
        for (String source : sources) {
            NoticeQuery.Builder builder = NoticeQuery.builder(source)
                    .unreadOnly(query.unreadOnly)
                    .laterOnly(query.laterOnly)
                    .page(Math.min(limit * 4, 1000), 0); // over-fetch; merged/paged below
            if (query.search != null && !query.search.isEmpty()) builder.search(query.search);
            if (query.include != null && !query.include.isEmpty()) builder.includeKeywords(query.include);
            if (query.exclude != null && !query.exclude.isEmpty()) builder.excludeKeywords(query.exclude);
            List<Long> tagIds = resolveTagIds(query.tags);
            if (!tagIds.isEmpty()) builder.tagIds(tagIds, true);
            collected.addAll(store.query(builder.build()));
        }
        Collections.sort(collected, new Comparator<CachedNotice>() {
            @Override public int compare(CachedNotice a, CachedNotice b) {
                long ta = a.content.publishedAtMillis, tb = b.content.publishedAtMillis;
                if (ta != tb) return ta > tb ? -1 : 1;
                return a.content.key.source.compareTo(b.content.key.source);
            }
        });
        List<InfoItem> out = new ArrayList<InfoItem>();
        int skipped = 0;
        for (CachedNotice cached : collected) {
            if (query.publishedAfterMs != null && cached.content.publishedAtMillis <= query.publishedAfterMs.longValue()) continue;
            if (skipped < offset) { skipped++; continue; }
            if (out.size() >= limit) break;
            out.add(project(cached, false));
        }
        return out;
    }

    private List<String> sourcesIn(InfoQuery query) {
        List<String> all = store.sources();
        if (query.sourceIn == null || query.sourceIn.isEmpty()) return all;
        List<String> wanted = new ArrayList<String>();
        for (String source : all) if (query.sourceIn.contains(source)) wanted.add(source);
        return wanted;
    }

    private List<Long> resolveTagIds(List<String> names) {
        List<Long> ids = new ArrayList<Long>();
        if (names == null || names.isEmpty()) return ids;
        for (NoticeTag tag : store.listTags()) {
            for (String name : names) if (tag.name.equalsIgnoreCase(name)) { ids.add(Long.valueOf(tag.id)); break; }
        }
        return ids;
    }

    private static int decodeCursor(String cursor) {
        if (cursor == null || cursor.isEmpty()) return 0;
        if (!cursor.startsWith("o:")) throw new IllegalArgumentException("Invalid cursor");
        try {
            int value = Integer.parseInt(cursor.substring(2));
            if (value < 0) throw new IllegalArgumentException("Invalid cursor");
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid cursor");
        }
    }

    private InfoItem project(CachedNotice cached, boolean withBody) {
        String body = cached.bodyCached && withBody ? store.bodyTextOf(cached.content.key) : null;
        String excerpt = null;
        if (body != null && body.length() > EXCERPT_CHARS) excerpt = body.substring(0, EXCERPT_CHARS);
        else if (body != null) excerpt = body;
        List<String> tagNames = new ArrayList<String>();
        for (NoticeTag tag : cached.tags) tagNames.add(tag.name);
        InfoItem.Flags flags = new InfoItem.Flags(cached.read, cached.later, cached.bodyCached);
        InfoItem.Provenance provenance = new InfoItem.Provenance(FETCHED_BY, null, "sqlite");
        return InfoItem.builder()
                .schemaVersion(1)
                .source(cached.content.key.source)
                .stableId(cached.content.key.stableId)
                .revision(store.revisionOf(cached.content.key))
                .title(cached.content.title)
                .publishedMs(cached.content.publishedAtMillis)
                .updatedAtMs(Long.valueOf(cached.refreshedAtMillis))
                .url(cached.content.originalUrl)
                .excerpt(excerpt)
                .bodyText(body)
                .tags(tagNames)
                .flags(flags)
                .provenance(provenance)
                .build();
    }

    /** Tag name lookup used by the patch sink to translate tagsRemove into tag ids. */
    Map<String, Long> tagsByName() {
        Map<String, Long> out = new LinkedHashMap<String, Long>();
        for (NoticeTag tag : store.listTags()) out.put(tag.name.toLowerCase(java.util.Locale.ROOT), Long.valueOf(tag.id));
        return out;
    }
}
