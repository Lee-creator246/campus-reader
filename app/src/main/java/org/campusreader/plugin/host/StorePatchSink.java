package org.campusreader.plugin.host;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.SummaryInput;
import org.campusreader.plugin.BridgeError;
import org.campusreader.plugin.IdempotencyKey;
import org.campusreader.plugin.InfoItem;
import org.campusreader.plugin.InfoPatch;
import org.campusreader.plugin.PatchOutcome;
import org.campusreader.plugin.PluginContext;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Platform-side arbiter for InfoPatch submissions (PluginContext.Patch). Enforces the frozen
 * D-01/D-04/D-06 decisions: derived results are recorded as first-class slots keyed by
 * idempotency key; only tag edits are materialized onto user-visible state; read-state,
 * schedule proposals, importance and summaries are recorded but never auto-applied.
 */
final class StorePatchSink implements PluginContext.Patch {
    private static final Pattern REVISION_TAIL = Pattern.compile("rev([0-9]{1,19})(?:/d[0-9a-f]{8})?$");

    private final CampusNoticeStore store;
    private final StoreNotices notices;
    private final String pluginId;

    StorePatchSink(CampusNoticeStore store, StoreNotices notices, String pluginId) {
        this.store = store;
        this.notices = notices;
        this.pluginId = pluginId;
    }

    @Override public PatchOutcome submit(InfoPatch patch) {
        if (patch == null) throw new IllegalArgumentException("Missing patch");
        patch.validate();
        InfoItem item = notices.get(patch.target.source, patch.target.stableId);
        if (item == null) throw new PluginBridgeException(new BridgeError(BridgeError.Code.UNAVAILABLE, "Target notice is not stored"));
        if (!patch.evidenceConsistentWith(item)) throw new PluginBridgeException(new BridgeError(BridgeError.Code.POLICY_DENIED, "Evidence quote is not a substring of the source"));
        NoticeKey key = CampusNoticeStore.summaryKey(patch.target.source, patch.target.stableId);
        long currentRevision = store.revisionOf(key);
        if (revisionOfKey(patch.idempotencyKey) != currentRevision) {
            throw new PluginBridgeException(new BridgeError(BridgeError.Code.STALE_TARGET, "Target changed since the plugin read it"));
        }
        String resultHash = SummaryInput.hash(patch.toJson());
        CampusNoticeStore.PluginSave save = store.savePluginResult(patch.idempotencyKey, pluginId,
                patch.target.source, patch.target.stableId, currentRevision, resultHash, patch.toJson(), patch.generatedAtMs);
        if (save == CampusNoticeStore.PluginSave.DUPLICATE) return PatchOutcome.DUPLICATE;
        applyTags(patch);
        return save == CampusNoticeStore.PluginSave.REPLACED ? PatchOutcome.REPLACED : PatchOutcome.ACCEPTED;
    }

    private static long revisionOfKey(String idempotencyKey) {
        Matcher matcher = REVISION_TAIL.matcher(idempotencyKey);
        if (!matcher.find()) throw new PluginBridgeException(new BridgeError(BridgeError.Code.BAD_ARGUMENT, "Idempotency key carries no revision"));
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            throw new PluginBridgeException(new BridgeError(BridgeError.Code.BAD_ARGUMENT, "Idempotency key revision is out of range"));
        }
    }

    /** Only tags touch user-visible state; everything else stays a recorded proposal (D-04). */
    private void applyTags(InfoPatch patch) {
        NoticeKey key = CampusNoticeStore.summaryKey(patch.target.source, patch.target.stableId);
        List<String> tagsAdd = patch.patch.tagsAdd;
        if (tagsAdd != null) {
            for (String name : tagsAdd) {
                if (name == null || name.isEmpty()) continue;
                org.campusreader.notices.NoticeTag tag = store.createTag(name);
                store.addTag(key, tag.id);
            }
        }
        List<String> tagsRemove = patch.patch.tagsRemove;
        if (tagsRemove != null && !tagsRemove.isEmpty()) {
            Map<String, Long> byName = notices.tagsByName();
            for (String name : tagsRemove) {
                if (name == null) continue;
                Long id = byName.get(name.toLowerCase(Locale.ROOT));
                if (id != null) store.removeTag(key, id.longValue());
            }
        }
    }

    /** Exposed for the dispatcher to purge derived-result history alongside claims. */
    int purgeResults(long cutoffMs, int maxPerPlugin) { return store.purgePluginResults(cutoffMs, maxPerPlugin); }

    static boolean keyLooksValid(String idempotencyKey) { return IdempotencyKey.isValid(idempotencyKey); }
}
