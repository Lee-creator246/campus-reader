package org.campusreader.reader;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.notices.NoticeKey;
import org.campusreader.notices.SummaryInput;
import org.campusreader.plugin.PluginKind;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginManifestParser;
import org.campusreader.plugin.PluginPermission;
import org.campusreader.plugin.host.NoticeEventPublisher;

import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The reader's existing RSS pipeline expressed as a BCPP source plugin (dogfooding R2).
 * {@link #refreshOnce} performs exactly the steps the refresh branch used to inline
 * (bounded fetch, strict parse, bounded upsert) and additionally publishes notice.new
 * events for first-inserted notices. The generated declarative manifest is parsed with
 * the same validator third-party plugins must pass; a validation failure is recorded as
 * a dogfooding signal and never blocks the refresh.
 */
public final class BuiltinRssSource {
    public static final String ID = "builtin-rss-sources";
    static final String VERSION = "0.9.1";
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final int NAME_LIMIT = 40;

    /** Outcome of one subscription refresh; counts and titles feed the unchanged UI messages. */
    public static final class Refresh {
        public final int itemCount;
        public final String feedTitle;
        public final boolean manifestValid;
        public final String manifestError;

        Refresh(int itemCount, String feedTitle, boolean manifestValid, String manifestError) {
            this.itemCount = itemCount;
            this.feedTitle = feedTitle;
            this.manifestValid = manifestValid;
            this.manifestError = manifestError;
        }
    }

    private BuiltinRssSource() { }

    /** Same pipeline the reader refresh branch used; throws exactly like the old inline code. */
    public static Refresh refreshOnce(Context context, String profile, String url, String title) throws IOException {
        ReaderHttp.Response response = ReaderHttp.get(url, MAX_BYTES, false);
        if (response.status != 200) throw new IOException("Feed HTTP " + response.status);
        RssParser.Feed feed;
        try {
            feed = RssParser.parse(url, response.url, response.text());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Feed parse failed", e);
        }
        CampusNoticeStore store = new CampusNoticeStore(context.getApplicationContext(), profile);
        List<NoticeKey> inserted;
        try {
            inserted = store.upsert(feed.items, System.currentTimeMillis()).insertedKeys;
        } finally {
            store.close();
        }
        if (!inserted.isEmpty()) NoticeEventPublisher.publishNew(context, profile, inserted);
        String label = feed.title != null && !feed.title.isEmpty() ? feed.title : title;
        String[] verdict = validateManifest(url, label);
        return new Refresh(feed.items.size(), feed.title, "ok".equals(verdict[0]), verdict[1]);
    }

    /** Builds the declarative manifest this source would ship, and parses it with the standard validator. */
    static String[] validateManifest(String url, String label) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return new String[]{"invalid", "manifest host missing"};
            String sourceId = "rss-" + RssParser.digest(url).substring(0, 12);
            String name = clamp(label != null && !label.isEmpty() ? label : host);
            List<String> domains = Collections.singletonList(host);
            PluginManifest manifest = PluginManifest.builder()
                    .id(sourceId)
                    .name(name)
                    .version(VERSION)
                    .kind(PluginKind.SOURCE)
                    .api(new PluginManifest.Api(1))
                    .minAppVersion("0.9.1")
                    .author(new PluginManifest.Author("campusreader-platform", SummaryInput.hash("campusreader-platform"), null))
                    .description("RSS subscription managed by the reader.")
                    .permissions(Arrays.asList(PluginPermission.SOURCE_REGISTER, PluginPermission.NOTICES_READ_METADATA))
                    .sources(Collections.singletonList(new PluginManifest.SourceDecl(
                            sourceId,
                            name,
                            new PluginManifest.FetchDecl("rss", url, domains, 15, false, MAX_BYTES),
                            new PluginManifest.IdPolicyDecl("rss-digest"))))
                    .build();
            PluginManifestParser.Result result = PluginManifestParser.parse(manifest.toJson());
            return result.warnings.isEmpty()
                    ? new String[]{"ok", null}
                    : new String[]{"warning", result.warnings.get(0)};
        } catch (Exception failure) {
            return new String[]{"invalid", failure.getMessage()};
        }
    }

    private static String clamp(String value) {
        String trimmed = value.trim();
        return trimmed.length() > NAME_LIMIT ? trimmed.substring(0, NAME_LIMIT) : trimmed;
    }
}
