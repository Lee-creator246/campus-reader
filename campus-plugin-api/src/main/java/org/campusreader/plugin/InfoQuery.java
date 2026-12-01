package org.campusreader.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Unified read query over the notice projection (BCPP Data v1); tags match ALL of the list. */
public final class InfoQuery {
    public final boolean unreadOnly;
    public final boolean laterOnly;
    public final String search;
    public final List<String> include;
    public final List<String> exclude;
    public final List<String> tags;
    public final List<String> sourceIn;
    public final Long publishedAfterMs;
    public final int limit;
    public final String cursor;

    private InfoQuery(Builder builder) {
        this.unreadOnly = builder.unreadOnly;
        this.laterOnly = builder.laterOnly;
        this.search = builder.search;
        this.include = builder.include;
        this.exclude = builder.exclude;
        this.tags = builder.tags;
        this.sourceIn = builder.sourceIn;
        this.publishedAfterMs = builder.publishedAfterMs;
        this.limit = builder.limit;
        this.cursor = builder.cursor;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private boolean unreadOnly;
        private boolean laterOnly;
        private String search;
        private List<String> include;
        private List<String> exclude;
        private List<String> tags;
        private List<String> sourceIn;
        private Long publishedAfterMs;
        private int limit = 50;
        private String cursor;

        public Builder unreadOnly(boolean value) { this.unreadOnly = value; return this; }
        public Builder laterOnly(boolean value) { this.laterOnly = value; return this; }
        public Builder search(String value) { this.search = value; return this; }
        public Builder include(List<String> value) { this.include = value; return this; }
        public Builder exclude(List<String> value) { this.exclude = value; return this; }
        public Builder tags(List<String> value) { this.tags = value; return this; }
        public Builder sourceIn(List<String> value) { this.sourceIn = value; return this; }
        public Builder publishedAfterMs(Long value) { this.publishedAfterMs = value; return this; }
        public Builder limit(int value) { this.limit = value; return this; }
        public Builder cursor(String value) { this.cursor = value; return this; }

        public InfoQuery build() {
            if (limit < 1 || limit > 100) {
                throw new IllegalStateException("info query builder: limit out of range 1..100");
            }
            validateList(include, "include");
            validateList(exclude, "exclude");
            validateList(tags, "tags");
            validateList(sourceIn, "sourceIn");
            if (search != null && (search.isEmpty() || search.length() > 200)) {
                throw new IllegalStateException("info query builder: search length out of range");
            }
            if (cursor != null && (cursor.isEmpty() || cursor.length() > 256)) {
                throw new IllegalStateException("info query builder: cursor length out of range");
            }
            return new InfoQuery(this);
        }

        private void validateList(List<String> values, String name) {
            if (values == null) {
                return;
            }
            int max = "tags".equals(name) ? 8 : 20;
            if (values.size() > max) {
                throw new IllegalStateException("info query builder: " + name + " more than " + max + " items");
            }
            for (String value : values) {
                if (value == null || value.isEmpty() || value.length() > 64) {
                    throw new IllegalStateException("info query builder: " + name + " element length out of range");
                }
            }
        }
    }

    public String toJson() {
        StrictJson.Writer w = new StrictJson.Writer();
        w.beginObject();
        if (unreadOnly) {
            w.name("unreadOnly").value(true);
        }
        if (laterOnly) {
            w.name("laterOnly").value(true);
        }
        if (search != null) {
            w.name("search").value(search);
        }
        words(w, "include", include);
        words(w, "exclude", exclude);
        words(w, "tags", tags);
        words(w, "sourceIn", sourceIn);
        if (publishedAfterMs != null) {
            w.name("publishedAfterMs").value(publishedAfterMs.longValue());
        }
        if (limit != 50) {
            w.name("limit").value(limit);
        }
        if (cursor != null) {
            w.name("cursor").value(cursor);
        }
        w.endObject();
        return w.toString();
    }

    private static void words(StrictJson.Writer w, String key, List<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        w.name(key).beginArray();
        for (String value : values) {
            w.value(value);
        }
        w.endArray();
    }

    public static InfoQuery fromJson(String text) {
        Object root = StrictJson.parse(text);
        if (!(root instanceof Map)) {
            throw new IllegalArgumentException("infoquery: root must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        String path = "infoquery";
        Builder b = InfoQuery.builder()
                .unreadOnly(Boolean.TRUE.equals(map.get("unreadOnly")))
                .laterOnly(Boolean.TRUE.equals(map.get("laterOnly")))
                .search(JsonFields.str(map, "search", 1, 200, false, path))
                .include(words(map, "include", 20, path))
                .exclude(words(map, "exclude", 20, path))
                .tags(words(map, "tags", 8, path))
                .sourceIn(words(map, "sourceIn", 8, path))
                .publishedAfterMs(JsonFields.num(map, "publishedAfterMs", false, path))
                .cursor(JsonFields.str(map, "cursor", 1, 256, false, path));
        Long limit = JsonFields.num(map, "limit", false, path);
        if (limit != null) {
            b.limit(limit.intValue());
        }
        return b.build();
    }

    private static List<String> words(Map<String, Object> map, String key, int max, String path) {
        List<Object> items = JsonFields.array(map, key, max, false, path);
        if (items == null) {
            return null;
        }
        List<String> values = new ArrayList<String>(items.size());
        for (Object item : items) {
            if (!(item instanceof String) || ((String) item).isEmpty() || ((String) item).length() > 64) {
                throw new IllegalArgumentException(path + "." + key + "[]: bad element");
            }
            values.add((String) item);
        }
        return values;
    }
}
