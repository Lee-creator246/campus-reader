package org.campusreader.plugin;

import java.util.Collections;
import java.util.Map;

/**
 * BCPP Events v1 wire envelope. At-least-once delivery with dedupeKey idempotency;
 * 72h TTL; custom plugin events carry a smaller payload ceiling.
 */
public final class EventEnvelope {
    public final String eventId;
    public final String type;
    public final long occurredAtMs;
    public final long expiresAtMs;
    public final PluginProducer producer;
    public final String dedupeKey;
    public final Map<String, Object> payload;

    private EventEnvelope(Builder builder) {
        this.eventId = builder.eventId;
        this.type = builder.type;
        this.occurredAtMs = builder.occurredAtMs;
        this.expiresAtMs = builder.expiresAtMs;
        this.producer = builder.producer;
        this.dedupeKey = builder.dedupeKey;
        this.payload = builder.payload == null ? null : Collections.unmodifiableMap(builder.payload);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String eventId;
        private String type;
        private long occurredAtMs = -1;
        private long expiresAtMs = 0;
        private PluginProducer producer;
        private String dedupeKey;
        private Map<String, Object> payload;

        public Builder eventId(String value) { this.eventId = value; return this; }
        public Builder type(String value) { this.type = value; return this; }
        public Builder occurredAtMs(long value) { this.occurredAtMs = value; return this; }
        public Builder expiresAtMs(long value) { this.expiresAtMs = value; return this; }
        public Builder producer(PluginProducer value) { this.producer = value; return this; }
        public Builder dedupeKey(String value) { this.dedupeKey = value; return this; }
        public Builder payload(Map<String, Object> value) { this.payload = value; return this; }

        public EventEnvelope build() {
            if (eventId == null || eventId.isEmpty() || eventId.length() > 64) {
                throw new IllegalStateException("event envelope builder: eventId missing or too long");
            }
            if (type == null || type.isEmpty()) {
                throw new IllegalStateException("event envelope builder: type missing");
            }
            if (occurredAtMs <= 0) {
                throw new IllegalStateException("event envelope builder: occurredAtMs missing");
            }
            if (producer == null) {
                throw new IllegalStateException("event envelope builder: producer missing");
            }
            if (dedupeKey == null || dedupeKey.isEmpty() || dedupeKey.length() > 256) {
                throw new IllegalStateException("event envelope builder: dedupeKey missing or too long");
            }
            return new EventEnvelope(this);
        }
    }

    public void validate() {
        if (PluginEventType.isPlatform(type)) {
            if (!PluginProducer.PLATFORM_ID.equals(producer.pluginId)) {
                throw new IllegalArgumentException("event envelope: platform events are platform-issued");
            }
        } else if (!PluginEventType.isValidCustom(type, producer.pluginId)) {
            throw new IllegalArgumentException("event envelope: type not allowed for this producer");
        }
        if (expiresAtMs != 0) {
            if (expiresAtMs < occurredAtMs) {
                throw new IllegalArgumentException("event envelope: expiresAtMs before occurrence");
            }
            if (expiresAtMs > occurredAtMs + PluginContract.EVENT_TTL_MS) {
                throw new IllegalArgumentException("event envelope: expiry exceeds TTL");
            }
        }
        if (payload != null) {
            long maxBytes = PluginEventType.isPlatform(type)
                    ? PluginContract.MAX_EVENT_PAYLOAD_BYTES
                    : PluginContract.MAX_PLUGIN_EVENT_PAYLOAD_BYTES;
            if (StrictJson.serializedByteLength(payload) > maxBytes) {
                throw new IllegalArgumentException("event envelope: payload too large");
            }
        }
    }

    public String toJson() {
        StrictJson.Writer w = new StrictJson.Writer();
        w.beginObject();
        w.name("eventId").value(eventId);
        w.name("type").value(type);
        w.name("occurredAtMs").value(occurredAtMs);
        if (expiresAtMs != 0) {
            w.name("expiresAtMs").value(expiresAtMs);
        }
        w.name("producer").beginObject();
        w.name("pluginId").value(producer.pluginId);
        w.name("pluginVersion").value(producer.pluginVersion);
        w.endObject();
        w.name("dedupeKey").value(dedupeKey);
        if (payload != null && !payload.isEmpty()) {
            w.name("payload");
            StrictJson.writeValue(w, payload);
        }
        w.endObject();
        return w.toString();
    }

    public static EventEnvelope fromJson(String text) {
        Object root = StrictJson.parse(text);
        if (!(root instanceof Map)) {
            throw new IllegalArgumentException("event: root must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        String path = "event";
        String[] allowed = {"eventId", "type", "occurredAtMs", "expiresAtMs", "producer",
                "dedupeKey", "payload"};
        for (String key : map.keySet()) {
            if (!java.util.Arrays.asList(allowed).contains(key)) {
                throw new IllegalArgumentException(path + "." + key + ": unknown key");
            }
        }
        Long occurred = JsonFields.num(map, "occurredAtMs", true, path);
        Long expires = JsonFields.num(map, "expiresAtMs", false, path);
        Map<String, Object> producerMap = JsonFields.obj(map, "producer", true, path);
        PluginProducer producer = new PluginProducer(
                JsonFields.str(producerMap, "pluginId", 1, 64, true, path + ".producer"),
                JsonFields.str(producerMap, "pluginVersion", 1, 64, true, path + ".producer"));
        Map<String, Object> payload = JsonFields.obj(map, "payload", false, path);
        EventEnvelope envelope = EventEnvelope.builder()
                .eventId(JsonFields.str(map, "eventId", 1, 64, true, path))
                .type(JsonFields.str(map, "type", 1, 96, true, path))
                .occurredAtMs(occurred)
                .expiresAtMs(expires == null ? 0 : expires.longValue())
                .producer(producer)
                .dedupeKey(JsonFields.str(map, "dedupeKey", 1, 256, true, path))
                .payload(payload)
                .build();
        envelope.validate();
        return envelope;
    }
}
