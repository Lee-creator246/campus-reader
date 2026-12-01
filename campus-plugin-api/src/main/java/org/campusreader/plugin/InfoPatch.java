package org.campusreader.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The only write path plugins have into user data (BCPP Data v1): a signed-in-content patch
 * envelope with producer, evidence, idempotency key, and a suggestion body the platform
 * adjudicates. Plugins never write original notices.
 */
public final class InfoPatch {
    public static final String SUGGEST_READ = "read";
    public static final String SUGGEST_UNREAD = "unread";
    private static final String[] EVIDENCE_FIELDS = {"title", "excerpt", "bodyText", "url"};

    public final int schemaVersion;
    public final Target target;
    public final PluginProducer producer;
    public final long generatedAtMs;
    public final String idempotencyKey;
    public final List<Evidence> evidence;
    public final PatchBody patch;

    private InfoPatch(Builder builder) {
        this.schemaVersion = builder.schemaVersion;
        this.target = builder.target;
        this.producer = builder.producer;
        this.generatedAtMs = builder.generatedAtMs;
        this.idempotencyKey = builder.idempotencyKey;
        this.evidence = builder.evidence;
        this.patch = builder.patch;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int schemaVersion = PluginContract.DATA_SCHEMA_VERSION;
        private Target target;
        private PluginProducer producer;
        private long generatedAtMs = -1;
        private String idempotencyKey;
        private List<Evidence> evidence;
        private PatchBody patch;

        public Builder schemaVersion(int value) {
            if (value < 1) {
                throw new IllegalArgumentException("info patch builder: schemaVersion must be >= 1");
            }
            this.schemaVersion = value;
            return this;
        }
        public Builder target(Target value) { this.target = value; return this; }
        public Builder producer(PluginProducer value) { this.producer = value; return this; }
        public Builder generatedAtMs(long value) { this.generatedAtMs = value; return this; }
        public Builder idempotencyKey(String value) { this.idempotencyKey = value; return this; }
        public Builder evidence(List<Evidence> value) { this.evidence = value; return this; }
        public Builder patch(PatchBody value) { this.patch = value; return this; }

        public InfoPatch build() {
            if (target == null || producer == null || generatedAtMs < 0 || idempotencyKey == null
                    || evidence == null || evidence.isEmpty() || patch == null) {
                throw new IllegalStateException("info patch builder: envelope field missing");
            }
            return new InfoPatch(this);
        }
    }

    /** Envelope validation (D-02): five elements present and well-formed. */
    public void validate() {
        if (target.source == null || target.source.isEmpty() || target.stableId == null
                || target.stableId.isEmpty()) {
            throw new IllegalArgumentException("info patch: target incomplete");
        }
        if (!IdempotencyKey.isValid(idempotencyKey)) {
            throw new IllegalArgumentException("info patch: idempotency key rejected");
        }
        if (evidence.isEmpty() || evidence.size() > PluginContract.MAX_EVIDENCE_ITEMS) {
            throw new IllegalArgumentException("info patch: evidence count out of range");
        }
        for (Evidence item : evidence) {
            if (!java.util.Arrays.asList(EVIDENCE_FIELDS).contains(item.field)) {
                throw new IllegalArgumentException("info patch: evidence field unknown");
            }
        }
        patch.validate();
    }

    /**
     * D-03: every evidence quote MUST be a verbatim substring of the targeted field of the
     * projected item the platform served to the plugin.
     */
    public boolean evidenceConsistentWith(InfoItem item) {
        for (Evidence item2 : evidence) {
            String value = valueOf(item, item2.field);
            if (value == null || value.isEmpty() || item2.quote == null || item2.quote.isEmpty()) {
                return false;
            }
            if (!value.contains(item2.quote)) {
                return false;
            }
        }
        return true;
    }

    private static String valueOf(InfoItem item, String field) {
        if ("title".equals(field)) {
            return item.title;
        }
        if ("excerpt".equals(field)) {
            return item.excerpt;
        }
        if ("bodyText".equals(field)) {
            return item.bodyText;
        }
        if ("url".equals(field)) {
            return item.url;
        }
        return null;
    }

    public String toJson() {
        StrictJson.Writer w = new StrictJson.Writer();
        w.beginObject();
        w.name("schemaVersion").value(schemaVersion);
        w.name("target").beginObject();
        w.name("source").value(target.source);
        w.name("stableId").value(target.stableId);
        w.endObject();
        w.name("producer").beginObject();
        w.name("pluginId").value(producer.pluginId);
        w.name("pluginVersion").value(producer.pluginVersion);
        w.endObject();
        w.name("generatedAtMs").value(generatedAtMs);
        w.name("idempotencyKey").value(idempotencyKey);
        w.name("evidence").beginArray();
        for (Evidence item : evidence) {
            w.beginObject();
            w.name("field").value(item.field);
            w.name("quote").value(item.quote);
            if (item.basis != null) {
                w.name("basis").value(item.basis);
            }
            w.endObject();
        }
        w.endArray();
        w.name("patch").beginObject();
        if (patch.tagsAdd != null && !patch.tagsAdd.isEmpty()) {
            w.name("tagsAdd").beginArray();
            for (String tag : patch.tagsAdd) {
                w.value(tag);
            }
            w.endArray();
        }
        if (patch.tagsRemove != null && !patch.tagsRemove.isEmpty()) {
            w.name("tagsRemove").beginArray();
            for (String tag : patch.tagsRemove) {
                w.value(tag);
            }
            w.endArray();
        }
        if (patch.readStateSuggestion != null) {
            w.name("readStateSuggestion").value(patch.readStateSuggestion);
        }
        if (patch.scheduleProposal != null) {
            w.name("scheduleProposal").beginObject();
            w.name("title").value(patch.scheduleProposal.title);
            if (patch.scheduleProposal.dueAtMs != null) {
                w.name("dueAtMs").value(patch.scheduleProposal.dueAtMs.longValue());
            }
            if (patch.scheduleProposal.allDay) {
                w.name("allDay").value(true);
            }
            if (patch.scheduleProposal.location != null) {
                w.name("location").value(patch.scheduleProposal.location);
            }
            w.endObject();
        }
        if (patch.importanceHint != null) {
            w.name("importanceHint").value(patch.importanceHint.doubleValue());
        }
        if (patch.summary != null) {
            w.name("summary").beginObject();
            w.name("text").value(patch.summary.text);
            w.endObject();
        }
        w.endObject();
        w.endObject();
        return w.toString();
    }

    /** Strict parse: envelope fields required (D-02), unknown fields rejected. */
    public static InfoPatch fromJson(String text) {
        Object root = StrictJson.parse(text);
        if (!(root instanceof Map)) {
            throw new IllegalArgumentException("infopatch: root must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        String path = "infopatch";
        String[] allowed = {"schemaVersion", "target", "producer", "generatedAtMs", "idempotencyKey",
                "evidence", "patch"};
        for (String key : map.keySet()) {
            if (!java.util.Arrays.asList(allowed).contains(key)) {
                throw new IllegalArgumentException(path + "." + key + ": unknown key");
            }
        }
        Long schema = JsonFields.num(map, "schemaVersion", true, path);
        if (schema == null || schema < 1) {
            throw new IllegalArgumentException("infopatch.schemaVersion: must be >= 1");
        }
        Map<String, Object> targetMap = JsonFields.obj(map, "target", true, path);
        Target target = new Target(
                JsonFields.str(targetMap, "source", 1, 256, true, path + ".target"),
                JsonFields.str(targetMap, "stableId", 1, 256, true, path + ".target"));
        Map<String, Object> producerMap = JsonFields.obj(map, "producer", true, path);
        PluginProducer producer = new PluginProducer(
                JsonFields.str(producerMap, "pluginId", 1, 64, true, path + ".producer"),
                JsonFields.str(producerMap, "pluginVersion", 1, 64, true, path + ".producer"));
        Long generated = JsonFields.num(map, "generatedAtMs", true, path);
        String key = JsonFields.str(map, "idempotencyKey", 8, 600, true, path);
        List<Object> evidenceWires = JsonFields.array(map, "evidence",
                PluginContract.MAX_EVIDENCE_ITEMS, true, path);
        List<Evidence> evidence = new ArrayList<Evidence>();
        for (Object wire : evidenceWires) {
            if (!(wire instanceof Map)) {
                throw new IllegalArgumentException("infopatch.evidence[]: must be objects");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> item = (Map<String, Object>) wire;
            evidence.add(new Evidence(
                    JsonFields.str(item, "field", 1, 32, true, path + ".evidence[]"),
                    JsonFields.str(item, "quote", 1, 800, true, path + ".evidence[]"),
                    JsonFields.str(item, "basis", 1, 200, false, path + ".evidence[]")));
        }
        Map<String, Object> patchMap = JsonFields.obj(map, "patch", true, path);
        PatchBody body = readBody(patchMap, path);
        InfoPatch result = InfoPatch.builder()
                .schemaVersion(schema.intValue())
                .target(target)
                .producer(producer)
                .generatedAtMs(generated)
                .idempotencyKey(key)
                .evidence(evidence)
                .patch(body)
                .build();
        result.validate();
        return result;
    }

    @SuppressWarnings("unchecked")
    private static PatchBody readBody(Map<String, Object> patchMap, String path) {
        String bodyPath = path + ".patch";
        String[] bodyKeys = {"tagsAdd", "tagsRemove", "readStateSuggestion", "scheduleProposal",
                "importanceHint", "summary"};
        for (String key : patchMap.keySet()) {
            if (!java.util.Arrays.asList(bodyKeys).contains(key)) {
                throw new IllegalArgumentException(bodyPath + "." + key + ": unknown key");
            }
        }
        List<String> tagsAdd = words(patchMap, "tagsAdd", 8, bodyPath);
        List<String> tagsRemove = words(patchMap, "tagsRemove", 8, bodyPath);
        String readState = JsonFields.str(patchMap, "readStateSuggestion", 1, 16, false, bodyPath);
        if (readState != null && !SUGGEST_READ.equals(readState) && !SUGGEST_UNREAD.equals(readState)) {
            throw new IllegalArgumentException(bodyPath + ".readStateSuggestion: unknown value");
        }
        ScheduleProposal proposal = null;
        Map<String, Object> proposalMap = JsonFields.obj(patchMap, "scheduleProposal", false, bodyPath);
        if (proposalMap != null) {
            proposal = new ScheduleProposal(
                    JsonFields.str(proposalMap, "title", 1, 120, true, bodyPath + ".scheduleProposal"),
                    JsonFields.num(proposalMap, "dueAtMs", false, bodyPath + ".scheduleProposal"),
                    Boolean.TRUE.equals(proposalMap.get("allDay")),
                    JsonFields.str(proposalMap, "location", 1, 200, false, bodyPath + ".scheduleProposal"));
        }
        Double importance = null;
        Object importanceWire = patchMap.get("importanceHint");
        if (importanceWire != null) {
            if (!(importanceWire instanceof Double)) {
                throw new IllegalArgumentException(bodyPath + ".importanceHint: must be a number");
            }
            importance = (Double) importanceWire;
            if (importance < 0.0 || importance > 1.0) {
                throw new IllegalArgumentException(bodyPath + ".importanceHint: out of range 0..1");
            }
        }
        SummaryPatch summary = null;
        Map<String, Object> summaryMap = JsonFields.obj(patchMap, "summary", false, bodyPath);
        if (summaryMap != null) {
            summary = new SummaryPatch(
                    JsonFields.str(summaryMap, "text", 1, 2000, true, bodyPath + ".summary"));
        }
        return new PatchBody(tagsAdd, tagsRemove, readState, proposal, importance, summary);
    }

    private static List<String> words(Map<String, Object> map, String key, int max, String path) {
        List<Object> items = JsonFields.array(map, key, max, false, path);
        if (items == null) {
            return null;
        }
        List<String> values = new ArrayList<String>(items.size());
        for (Object item : items) {
            if (!(item instanceof String) || ((String) item).isEmpty() || ((String) item).length() > 24) {
                throw new IllegalArgumentException(path + "." + key + "[]: bad element");
            }
            values.add((String) item);
        }
        return values;
    }

    public static final class Target {
        public final String source;
        public final String stableId;

        public Target(String source, String stableId) {
            this.source = source;
            this.stableId = stableId;
        }
    }

    public static final class Evidence {
        public final String field;
        public final String quote;
        public final String basis;

        public Evidence(String field, String quote, String basis) {
            this.field = field;
            this.quote = quote;
            this.basis = basis;
        }
    }

    /** At least one field MUST be set; the platform adjudicates every suggestion. */
    public static final class PatchBody {
        public final List<String> tagsAdd;
        public final List<String> tagsRemove;
        public final String readStateSuggestion;
        public final ScheduleProposal scheduleProposal;
        public final Double importanceHint;
        public final SummaryPatch summary;

        public PatchBody(List<String> tagsAdd, List<String> tagsRemove, String readStateSuggestion,
                ScheduleProposal scheduleProposal, Double importanceHint, SummaryPatch summary) {
            this.tagsAdd = tagsAdd;
            this.tagsRemove = tagsRemove;
            this.readStateSuggestion = readStateSuggestion;
            this.scheduleProposal = scheduleProposal;
            this.importanceHint = importanceHint;
            this.summary = summary;
        }

        void validate() {
            boolean hasAny = (tagsAdd != null && !tagsAdd.isEmpty())
                    || (tagsRemove != null && !tagsRemove.isEmpty())
                    || readStateSuggestion != null
                    || scheduleProposal != null
                    || importanceHint != null
                    || summary != null;
            if (!hasAny) {
                throw new IllegalArgumentException("info patch body: empty");
            }
        }
    }

    /** D-04: proposals are suggestions only; the platform MUST NOT materialize reminders. */
    public static final class ScheduleProposal {
        public final String title;
        public final Long dueAtMs;
        public final boolean allDay;
        public final String location;

        public ScheduleProposal(String title, Long dueAtMs, boolean allDay, String location) {
            this.title = title;
            this.dueAtMs = dueAtMs;
            this.allDay = allDay;
            this.location = location;
        }
    }

    public static final class SummaryPatch {
        public final String text;

        public SummaryPatch(String text) {
            this.text = text;
        }
    }
}
