package org.campusreader.plugin.host;

import android.content.Context;
import android.util.Log;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.SummaryInput;
import org.campusreader.plugin.BuiltinPlugin;
import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.IdempotencyKey;
import org.campusreader.plugin.InfoItem;
import org.campusreader.plugin.InfoPatch;
import org.campusreader.plugin.PatchOutcome;
import org.campusreader.plugin.PluginContext;
import org.campusreader.plugin.PluginEventType;
import org.campusreader.plugin.PluginKind;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginManifestParser;
import org.campusreader.plugin.PluginPermission;
import org.campusreader.plugin.PluginProducer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builtin keyword tagger: the existing KeywordRules priority terms, expressed as a BCPP
 * logic plugin (dogfooding R2). Matches are evidence-backed; tags are the only applied
 * effect; the idempotency key binds to the rules fingerprint so a rules change re-tags with
 * a fresh key while an unchanged ruleset replays to DUPLICATE (D-01/D-06).
 * Ships disabled by default: no user-visible change until enabled in settings (R3).
 */
final class BuiltinKeywordTagger implements BuiltinPlugin {
    static final String ID = "builtin-keyword-tagger";
    static final String VERSION = "0.9.1";
    private static final int MAX_TAGS = 8;
    private static final int MAX_WORD_CHARS = 24;
    private static final String TAGGED = "Tagged: ";
    private static final String SKIPPED = "Skipped: ";
    private static final String REJECTED = "Rejected: ";

    private final Context appContext;
    private final String profile;
    private final CampusNoticeStore store;
    private final PluginManifest manifest;
    private final String manifestError;

    BuiltinKeywordTagger(Context appContext, String profile, CampusNoticeStore store) {
        this.appContext = appContext;
        this.profile = profile;
        this.store = store;
        PluginManifest built;
        String error = null;
        try {
            built = buildManifest();
            built.toJson(); // canonical serialization as part of self-validation
        } catch (RuntimeException failure) {
            built = null;
            error = failure.getMessage();
        }
        this.manifest = built;
        this.manifestError = error;
    }

    private static PluginManifest buildManifest() {
        List<PluginPermission> permissions = Arrays.asList(
                PluginPermission.NOTICES_READ_METADATA,
                PluginPermission.NOTICES_READ_BODY,
                PluginPermission.NOTICES_PATCH,
                PluginPermission.EVENTS_SUBSCRIBE);
        return PluginManifest.builder()
                .id(ID)
                .name("Keyword tagger")
                .version(VERSION)
                .kind(PluginKind.LOGIC)
                .entry("builtin://keyword-tagger")
                .api(new PluginManifest.Api(1))
                .minAppVersion("0.9.1")
                .author(new PluginManifest.Author("campusreader-platform", SummaryInput.hash("campusreader-platform"), null))
                .description("Tags notices containing the user's priority keywords; ships inside the app.")
                .permissions(permissions)
                .events(new PluginManifest.EventsDecl(Collections.singletonList(PluginEventType.NOTICE_NEW), new ArrayList<String>()))
                .hooks(new PluginManifest.Hooks(null, "onEvent", null, null))
                .build();
    }

    @Override public String id() { return ID; }

    @Override public List<String> eventSubscriptions() {
        return Collections.singletonList(PluginEventType.NOTICE_NEW);
    }

    @Override public void onEvent(PluginContext context, EventEnvelope event) {
        Map<String, Object> payload = event.payload;
        if (payload == null) return;
        Object source = payload.get("source");
        Object stableId = payload.get("stableId");
        if (!(source instanceof String) || !(stableId instanceof String)) return;
        InfoItem item = context.notices().get((String) source, (String) stableId);
        if (item == null) return; // evicted; nothing to tag
        org.campusreader.reader.KeywordRules rules = org.campusreader.reader.KeywordRules.load(appContext, profile);
        if (rules.loadFailed || !rules.priorityEnabled || rules.priorityWords.isEmpty()) {
            context.log().write("info", SKIPPED + "no active priority rules");
            return;
        }
        List<InfoPatch.Evidence> evidence = new ArrayList<InfoPatch.Evidence>();
        List<String> matched = new ArrayList<String>();
        collectMatches(item.title, "title", rules.priorityWords, evidence, matched);
        collectMatches(item.bodyText, "bodyText", rules.priorityWords, evidence, matched);
        if (matched.isEmpty()) return;
        String rulesDigest = SummaryInput.hash(rules.fingerprint()).substring(0, 8);
        String idempotencyKey = IdempotencyKey.build(ID, IdempotencyKey.Operation.TAG,
                item.source, item.stableId, item.revision, rulesDigest);
        InfoPatch patch;
        try {
            patch = InfoPatch.builder()
                    .schemaVersion(1)
                    .target(new InfoPatch.Target(item.source, item.stableId))
                    .producer(new PluginProducer(ID, VERSION))
                    .generatedAtMs(System.currentTimeMillis())
                    .idempotencyKey(idempotencyKey)
                    .evidence(evidence)
                    .patch(new InfoPatch.PatchBody(matched, null, null, null, null, null))
                    .build();
        } catch (RuntimeException invalidPatch) {
            context.log().write("warn", SKIPPED + invalidPatch.getMessage());
            return;
        }
        try {
            PatchOutcome outcome = context.patch().submit(patch);
            context.log().write("info", TAGGED + outcome.name() + " with " + matched.size() + " tag(s)");
        } catch (PluginBridgeException rejection) {
            context.log().write("warn", REJECTED + rejection.error().code.name());
        }
    }

    /** Finds the first occurrence of each word (case-folded) and keeps the original-case substring as evidence. */
    private static void collectMatches(String haystack, String field, List<String> words,
                                       List<InfoPatch.Evidence> evidence, List<String> matched) {
        if (haystack == null || haystack.isEmpty()) return;
        String folded = haystack.toLowerCase(Locale.ROOT);
        for (String word : words) {
            if (word == null || word.isEmpty() || word.length() > MAX_WORD_CHARS) continue;
            if (matched.size() >= MAX_TAGS) return;
            String foldedWord = word.toLowerCase(Locale.ROOT);
            int index = folded.indexOf(foldedWord);
            if (index < 0 || matched.contains(word)) continue;
            matched.add(word);
            int end = Math.min(haystack.length(), index + foldedWord.length());
            evidence.add(new InfoPatch.Evidence(field, haystack.substring(index, end), "priority keyword match"));
        }
    }

    /** Dogfooding signal: the builtin manifest must satisfy the very same parser as third-party ones. */
    boolean manifestValid() {
        if (manifestError != null || manifest == null) return false;
        try {
            return PluginManifestParser.parse(manifest.toJson()).warnings.isEmpty();
        } catch (RuntimeException failure) {
            return false;
        }
    }
}
