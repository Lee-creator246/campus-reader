package org.campusreader.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The unified read-only notice projection (BCPP Data v1). Plugins receive these; only the
 * platform writes them. Unknown fields are ignored on parse so newer senders stay readable
 * (schemaVersion downgrade, D-07).
 */
public final class InfoItem {
    public final int schemaVersion;
    public final String source;
    public final String stableId;
    public final long revision;
    public final String title;
    public final long publishedMs;
    public final Long updatedAtMs;
    public final String url;
    public final String excerpt;
    public final String bodyText;
    public final List<String> tags;
    public final Summary summary;
    public final Flags flags;
    public final Provenance provenance;

    private InfoItem(Builder builder) {
        this.schemaVersion = builder.schemaVersion;
        this.source = builder.source;
        this.stableId = builder.stableId;
        this.revision = builder.revision;
        this.title = builder.title;
        this.publishedMs = builder.publishedMs;
        this.updatedAtMs = builder.updatedAtMs;
        this.url = builder.url;
        this.excerpt = builder.excerpt;
        this.bodyText = builder.bodyText;
        this.tags = builder.tags;
        this.summary = builder.summary;
        this.flags = builder.flags;
        this.provenance = builder.provenance;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int schemaVersion = PluginContract.DATA_SCHEMA_VERSION;
        private String source;
        private String stableId;
        private long revision = -1;
        private String title;
        private long publishedMs = -1;
        private Long updatedAtMs;
        private String url;
        private String excerpt;
        private String bodyText;
        private List<String> tags;
        private Summary summary;
        private Flags flags;
        private Provenance provenance;

        public Builder schemaVersion(int value) {
            if (value < 1) {
                throw new IllegalArgumentException("info item builder: schemaVersion must be >= 1");
            }
            this.schemaVersion = value;
            return this;
        }
        public Builder source(String value) { this.source = value; return this; }
        public Builder stableId(String value) { this.stableId = value; return this; }
        public Builder revision(long value) { this.revision = value; return this; }
        public Builder title(String value) { this.title = value; return this; }
        public Builder publishedMs(long value) { this.publishedMs = value; return this; }
        public Builder updatedAtMs(Long value) { this.updatedAtMs = value; return this; }
        public Builder url(String value) { this.url = value; return this; }
        public Builder excerpt(String value) { this.excerpt = value; return this; }
        public Builder bodyText(String value) { this.bodyText = value; return this; }
        public Builder tags(List<String> value) { this.tags = value; return this; }
        public Builder summary(Summary value) { this.summary = value; return this; }
        public Builder flags(Flags value) { this.flags = value; return this; }
        public Builder provenance(Provenance value) { this.provenance = value; return this; }

        public InfoItem build() {
            if (source == null || stableId == null || revision < 0 || title == null || publishedMs < 0) {
                throw new IllegalStateException("info item builder: required field missing");
            }
            if (flags == null) {
                flags = new Flags(false, false, bodyText != null && !bodyText.isEmpty());
            }
            return new InfoItem(this);
        }
    }

    public String toJson() {
        StrictJson.Writer w = new StrictJson.Writer();
        w.beginObject();
        w.name("schemaVersion").value(schemaVersion);
        w.name("source").value(source);
        w.name("stableId").value(stableId);
        w.name("revision").value(revision);
        w.name("title").value(title);
        w.name("publishedMs").value(publishedMs);
        if (updatedAtMs != null) {
            w.name("updatedAtMs").value(updatedAtMs.longValue());
        }
        if (url != null) {
            w.name("url").value(url);
        }
        if (excerpt != null) {
            w.name("excerpt").value(excerpt);
        }
        if (bodyText != null) {
            w.name("bodyText").value(bodyText);
        }
        if (tags != null && !tags.isEmpty()) {
            w.name("tags").beginArray();
            for (String tag : tags) {
                w.value(tag);
            }
            w.endArray();
        }
        if (summary != null) {
            w.name("summary").beginObject();
            w.name("text").value(summary.text);
            if (summary.generatedAtMs != null) {
                w.name("generatedAtMs").value(summary.generatedAtMs.longValue());
            }
            if (summary.producer != null) {
                w.name("producer").beginObject();
                w.name("pluginId").value(summary.producer.pluginId);
                w.name("pluginVersion").value(summary.producer.pluginVersion);
                w.endObject();
            }
            w.endObject();
        }
        w.name("flags").beginObject();
        w.name("isRead").value(flags.isRead);
        w.name("isLater").value(flags.isLater);
        w.name("hasBody").value(flags.hasBody);
        w.endObject();
        if (provenance != null) {
            w.name("provenance").beginObject();
            w.name("fetchedBy").value(provenance.fetchedBy);
            if (provenance.sourceVersion != null) {
                w.name("sourceVersion").value(provenance.sourceVersion);
            }
            if (provenance.channel != null) {
                w.name("channel").value(provenance.channel);
            }
            w.endObject();
        }
        w.endObject();
        return w.toString();
    }

    /** Tolerant parse: unknown fields ignored, required fields enforced. */
    public static InfoItem fromJson(String text) {
        Object root = StrictJson.parse(text);
        if (!(root instanceof Map)) {
            throw new IllegalArgumentException("infoitem: root must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        String path = "infoitem";
        Long schema = JsonFields.num(map, "schemaVersion", true, path);
        if (schema == null || schema < 1) {
            throw new IllegalArgumentException("infoitem.schemaVersion: must be >= 1");
        }
        Builder b = InfoItem.builder()
                .schemaVersion(schema.intValue())
                .source(JsonFields.str(map, "source", 1, 256, true, path))
                .stableId(JsonFields.str(map, "stableId", 1, 256, true, path))
                .revision(requireRevision(map, path))
                .title(JsonFields.str(map, "title", 1, 500, true, path))
                .publishedMs(requirePublished(map, path))
                .updatedAtMs(JsonFields.num(map, "updatedAtMs", false, path))
                .url(JsonFields.str(map, "url", 1, 2048, false, path))
                .excerpt(JsonFields.str(map, "excerpt", 1, 300, false, path))
                .bodyText(JsonFields.str(map, "bodyText", 1, 1048576, false, path));
        List<Object> tagWires = JsonFields.array(map, "tags", PluginContract.MAX_INFO_ITEM_TAGS, false, path);
        if (tagWires != null) {
            List<String> tags = new ArrayList<String>(tagWires.size());
            for (Object tag : tagWires) {
                if (!(tag instanceof String)) {
                    throw new IllegalArgumentException("infoitem.tags[]: must be strings");
                }
                String value = (String) tag;
                if (value.isEmpty() || value.length() > 64) {
                    throw new IllegalArgumentException("infoitem.tags[]: length out of range");
                }
                tags.add(value);
            }
            b.tags(tags);
        }
        Map<String, Object> summaryMap = JsonFields.obj(map, "summary", false, path);
        if (summaryMap != null) {
            Summary summary = new Summary(
                    JsonFields.str(summaryMap, "text", 1, 2000, true, path + ".summary"),
                    JsonFields.num(summaryMap, "generatedAtMs", false, path + ".summary"),
                    producer(summaryMap, path + ".summary"));
            b.summary(summary);
        }
        Map<String, Object> flagsMap = JsonFields.obj(map, "flags", false, path);
        if (flagsMap != null) {
            b.flags(new Flags(Boolean.TRUE.equals(flagsMap.get("isRead")),
                    Boolean.TRUE.equals(flagsMap.get("isLater")),
                    Boolean.TRUE.equals(flagsMap.get("hasBody"))));
        }
        Map<String, Object> provenanceMap = JsonFields.obj(map, "provenance", false, path);
        if (provenanceMap != null) {
            b.provenance(new Provenance(
                    JsonFields.str(provenanceMap, "fetchedBy", 1, 64, true, path + ".provenance"),
                    JsonFields.str(provenanceMap, "sourceVersion", 1, 64, false, path + ".provenance"),
                    JsonFields.str(provenanceMap, "channel", 1, 32, false, path + ".provenance")));
        }
        return b.build();
    }

    private static long requireRevision(Map<String, Object> map, String path) {
        Long revision = JsonFields.num(map, "revision", true, path);
        if (revision == null || revision < 0) {
            throw new IllegalArgumentException("infoitem.revision: must be >= 0");
        }
        return revision;
    }

    private static long requirePublished(Map<String, Object> map, String path) {
        Long published = JsonFields.num(map, "publishedMs", true, path);
        if (published == null || published < 0) {
            throw new IllegalArgumentException("infoitem.publishedMs: must be >= 0");
        }
        return published;
    }

    private static PluginProducer producer(Map<String, Object> map, String path) {
        Map<String, Object> producerMap = JsonFields.obj(map, "producer", false, path);
        if (producerMap == null) {
            return null;
        }
        return new PluginProducer(
                JsonFields.str(producerMap, "pluginId", 1, 64, true, path + ".producer"),
                JsonFields.str(producerMap, "pluginVersion", 1, 64, true, path + ".producer"));
    }

    /** Derived summary content; always paired with producer metadata for audits. */
    public static final class Summary {
        public final String text;
        public final Long generatedAtMs;
        public final PluginProducer producer;

        public Summary(String text, Long generatedAtMs, PluginProducer producer) {
            this.text = text;
            this.generatedAtMs = generatedAtMs;
            this.producer = producer;
        }
    }

    /** User state projection; suggestions never overwrite values the user set manually. */
    public static final class Flags {
        public final boolean isRead;
        public final boolean isLater;
        public final boolean hasBody;

        public Flags(boolean isRead, boolean isLater, boolean hasBody) {
            this.isRead = isRead;
            this.isLater = isLater;
            this.hasBody = hasBody;
        }
    }

    public static final class Provenance {
        public final String fetchedBy;
        public final String sourceVersion;
        public final String channel;

        public Provenance(String fetchedBy, String sourceVersion, String channel) {
            this.fetchedBy = fetchedBy;
            this.sourceVersion = sourceVersion;
            this.channel = channel;
        }
    }
}
