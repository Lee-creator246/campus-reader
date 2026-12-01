import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.IdempotencyKey;
import org.campusreader.plugin.InfoItem;
import org.campusreader.plugin.InfoPatch;
import org.campusreader.plugin.PluginContract;
import org.campusreader.plugin.PluginEventType;
import org.campusreader.plugin.PluginPermission;
import org.campusreader.plugin.PluginProducer;

/** BCPP/Data + Events conformance (D-series): envelope integrity, idempotency, tolerance. */
public final class PluginDataChecks {
    private static int checked;
    private static final String ITEM_JSON = "{"
            + "\"schemaVersion\":1,\"source\":\"rss:abcdef12\",\"stableId\":\"n1\","
            + "\"revision\":3,\"title\":\"关于2026年寒假放假安排的通知\",\"publishedMs\":1730000000000,"
            + "\"excerpt\":\"关于2026年寒假放假安排的通知全文如下\","
            + "\"bodyText\":\"关于2026年寒假放假安排的通知全文如下,请查收。\","
            + "\"provenance\":{\"fetchedBy\":\"rss-digest\"}}";
    private static final String PATCH_JSON = "{"
            + "\"schemaVersion\":1,"
            + "\"target\":{\"source\":\"rss:abcdef12\",\"stableId\":\"n1\"},"
            + "\"producer\":{\"pluginId\":\"ddl-extractor\",\"pluginVersion\":\"1.0.0\"},"
            + "\"generatedAtMs\":1730000100000,"
            + "\"idempotencyKey\":\"ddl-extractor/extract/rss:abcdef12/n1/rev3\","
            + "\"evidence\":[{\"field\":\"title\",\"quote\":\"寒假\",\"basis\":\"deadline in title\"}],"
            + "\"patch\":{\"tagsAdd\":[\"日程\"],\"readStateSuggestion\":\"unread\","
            + "\"scheduleProposal\":{\"title\":\"寒假安排\",\"dueAtMs\":1730500000000,\"allDay\":true}}}";

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checked++; }
    private static void rejectsItem(String text, String message) {
        try { InfoItem.fromJson(text); }
        catch (IllegalArgumentException expected) { checked++; return; }
        throw new AssertionError(message);
    }
    private static void rejectsPatch(String text, String message) {
        try { InfoPatch.fromJson(text); }
        catch (IllegalArgumentException expected) { checked++; return; }
        throw new AssertionError(message);
    }
    private static void rejectsRuntime(Runnable action, String message) {
        try { action.run(); }
        catch (RuntimeException expected) { checked++; return; }
        throw new AssertionError(message);
    }
    private static String repeat(char c, int count) { char[] text = new char[count]; java.util.Arrays.fill(text, c); return new String(text); }

    public static void main(String[] args) {
        // D01: schemaVersion and revision are mandatory identity fields.
        rejectsItem(ITEM_JSON.replace("\"schemaVersion\":1,", ""), "D01 InfoItem without schemaVersion accepted");
        rejectsItem(ITEM_JSON.replace("\"revision\":3,", ""), "D01 InfoItem without revision accepted");
        InfoItem item = InfoItem.fromJson(ITEM_JSON);
        check(item.revision == 3 && item.provenance.fetchedBy.equals("rss-digest"), "D01 valid InfoItem rejected");
        // D02: the patch envelope requires producer, generatedAtMs, idempotencyKey, evidence, patch.
        rejectsPatch(PATCH_JSON.replace("\"idempotencyKey\":\"ddl-extractor/extract/rss:abcdef12/n1/rev3\",", ""), "D02 InfoPatch without idempotencyKey accepted");
        rejectsPatch(PATCH_JSON.replace("\"producer\":{\"pluginId\":\"ddl-extractor\",\"pluginVersion\":\"1.0.0\"},", ""), "D02 InfoPatch without producer accepted");
        rejectsPatch(PATCH_JSON.replace("\"evidence\":[{\"field\":\"title\",\"quote\":\"寒假\",\"basis\":\"deadline in title\"}],", ""), "D02 InfoPatch without evidence accepted");
        InfoPatch patch = InfoPatch.fromJson(PATCH_JSON);
        check(patch.schemaVersion == 1 && patch.producer.pluginId.equals("ddl-extractor"), "D02 valid InfoPatch rejected");
        // D03: evidence quotes must be verbatim substrings of the targeted projection fields.
        InfoItem titleOnly = InfoItem.builder()
                .source("rss:abcdef12").stableId("n1").revision(3)
                .title("关于2026年寒假放假安排的通知").publishedMs(1730000000000L)
                .provenance(new InfoItem.Provenance("rss-digest", null, null)).build();
        check(patch.evidenceConsistentWith(titleOnly), "D03 verbatim quote flagged inconsistent");
        InfoPatch forged = InfoPatch.fromJson(PATCH_JSON.replace("\"quote\":\"寒假\"", "\"quote\":\"放假通知汇总\""));
        check(!forged.evidenceConsistentWith(titleOnly), "D03 non-substring quote accepted");
        // D04: version data must never enter the idempotency key (structural + shape checks).
        String key = IdempotencyKey.build("ddl-extractor", IdempotencyKey.Operation.EXTRACT, "rss:abcdef12", "n1", 3);
        check(PluginContract.isValidIdempotencyKey(key), "D04 generated key rejected");
        check(!key.contains("1.0.0"), "D04 generated key embeds a version segment");
        check(!PluginContract.isValidIdempotencyKey("ddl-extractor/v1.0.0/extract/rss:abcdef12/n1/rev3"), "D04 version-segmented key accepted");
        check(!PluginContract.isValidIdempotencyKey("ddl-extractor/summarize/a/b/revX"), "D04 malformed revision accepted");
        // D05: same inputs always produce the same key (replays dedupe, not duplicate rows).
        String again = IdempotencyKey.build("ddl-extractor", IdempotencyKey.Operation.EXTRACT, "rss:abcdef12", "n1", 3);
        check(key.equals(again), "D05 key construction not deterministic");
        // D06: a new source revision yields a new identity, enabling safe re-analysis.
        String nextRevision = IdempotencyKey.build("ddl-extractor", IdempotencyKey.Operation.EXTRACT, "rss:abcdef12", "n1", 4);
        check(!key.equals(nextRevision), "D06 revision bump did not change the derived identity");
        // D07: higher data schema versions parse with unknown fields ignored.
        InfoItem future = InfoItem.fromJson(ITEM_JSON.replace("\"schemaVersion\":1,", "\"schemaVersion\":2,\"futureField\":true,"));
        check(future.revision == 3, "D07 forward-compatible parse rejected");
        // D08: read-state suggestions are enum-bound; the platform still adjudicates manually set values.
        rejectsPatch(PATCH_JSON.replace("\"readStateSuggestion\":\"unread\"", "\"readStateSuggestion\":\"purge\""), "D08 unknown read-state suggestion accepted");
        InfoPatch suggested = InfoPatch.fromJson(PATCH_JSON.replace("\"readStateSuggestion\":\"unread\"", "\"readStateSuggestion\":\"read\""));
        check(suggested.patch.readStateSuggestion.equals("read"), "D08 valid read-state suggestion rejected");
        // Contract: blacklist and permission wire names stay stable.
        check(PluginContract.isBlacklistedHost("vpn.bupt.edu.cn") && PluginContract.isBlacklistedHost("auth.bupt.edu.cn")
                && !PluginContract.isBlacklistedHost("lib.bupt.edu.cn"), "Portal blacklist drifted");
        check(PluginPermission.fromWire("notices.read:body") != null, "Permission wire name lost");
        check(PluginPermission.fromWire("notices.read") == null, "Unknown permission wire accepted");
        // Events: envelope integrity.
        PluginProducer platform = new PluginProducer(PluginProducer.PLATFORM_ID, "1.0.0");
        EventEnvelope platformEvent = EventEnvelope.builder()
                .eventId("e-1").type(PluginEventType.NOTICE_NEW).occurredAtMs(1730000000000L)
                .producer(platform).dedupeKey("refresh-1").build();
        platformEvent.validate();
        EventEnvelope roundtrip = EventEnvelope.fromJson(platformEvent.toJson());
        check(roundtrip.dedupeKey.equals("refresh-1") && roundtrip.eventId.equals("e-1"), "Event envelope roundtrip degraded");
        rejectsRuntime(() -> EventEnvelope.builder().eventId("e-2").type(PluginEventType.NOTICE_NEW)
                .occurredAtMs(1730000000000L).producer(platform).build(), "Envelope without dedupeKey accepted");
        rejectsRuntime(() -> EventEnvelope.builder().eventId("e-3").type(PluginEventType.NOTICE_NEW)
                .occurredAtMs(1730000000000L).dedupeKey("k").build(), "Envelope missing producer accepted");
        PluginProducer plugin = new PluginProducer("ddl-extractor", "1.0.0");
        EventEnvelope custom = EventEnvelope.builder().eventId("e-4")
                .type("plugin:ddl-extractor:analysis-done").occurredAtMs(1730000000000L)
                .expiresAtMs(1730000000000L + PluginContract.EVENT_TTL_MS)
                .producer(plugin).dedupeKey("run-1")
                .payload(java.util.Collections.<String, Object>singletonMap("count", 7)).build();
        custom.validate();
        rejectsRuntime(() -> EventEnvelope.builder().eventId("e-5")
                .type("plugin:ddl-extractor:analysis-done").occurredAtMs(1730000000000L)
                .producer(platform).dedupeKey("k").build().validate(), "Custom event issued by the platform accepted");
        rejectsRuntime(() -> EventEnvelope.builder().eventId("e-6").type(PluginEventType.NOTICE_NEW)
                .occurredAtMs(1730000000000L).producer(plugin).dedupeKey("k").build().validate(), "Platform event issued by a plugin accepted");
        rejectsRuntime(() -> EventEnvelope.builder().eventId("e-7")
                .type("plugin:ddl-extractor:analysis-done").occurredAtMs(1730000000000L)
                .expiresAtMs(1730000000000L + PluginContract.EVENT_TTL_MS + 1)
                .producer(plugin).dedupeKey("k").build().validate(), "Envelope exceeding the 72h TTL accepted");
        rejectsRuntime(() -> EventEnvelope.builder().eventId("e-8")
                .type("plugin:ddl-extractor:analysis-done").occurredAtMs(1730000000000L)
                .producer(plugin).dedupeKey("k")
                .payload(java.util.Collections.<String, Object>singletonMap("blob", repeat('a', PluginContract.MAX_PLUGIN_EVENT_PAYLOAD_BYTES)))
                .build().validate(), "Oversized plugin event payload accepted");
        try { EventEnvelope.fromJson("{\"eventId\":\"e-9\",\"type\":\"notice.new\",\"occurredAtMs\":1730000000000,\"producer\":{\"pluginId\":\"platform\",\"pluginVersion\":\"1.0.0\"},\"dedupeKey\":\"k\",\"sneaky\":true}");
            throw new AssertionError("Unknown event key accepted"); }
        catch (IllegalArgumentException expected) { checked++; }
        System.out.println("plugin data checks passed: " + checked);
    }
}
