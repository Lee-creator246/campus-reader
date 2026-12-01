import org.campusreader.plugin.PluginContract;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginManifestParser;

/** BCPP/Manifest v1 conformance (M-series): whitelist parsing, red lines, kind rules. */
public final class PluginManifestChecks {
    private static int checked;
    private static final String FINGERPRINT =
            "a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4";
    private static final String AUTHOR = "\"name\":\"Platform\",\"fingerprint\":\"" + FINGERPRINT + "\"";
    private static final String SOURCE_MANIFEST = "{"
            + "\"format\":\"bcpp.plugin.manifest\",\"formatVersion\":1,"
            + "\"id\":\"lib-notices\",\"name\":\"Library Notices\",\"version\":\"1.0.0\","
            + "\"kind\":\"source\",\"api\":{\"minApiVersion\":1},\"minAppVersion\":\"0.9.1\","
            + "\"author\":{" + AUTHOR + "},"
            + "\"description\":\"Campus library announcements via RSS.\","
            + "\"permissions\":[\"source.register\"],"
            + "\"sources\":[{\"sourceId\":\"lib-news\",\"label\":\"Library notices\","
            + "\"fetch\":{\"type\":\"rss\",\"url\":\"https://lib.bupt.edu.cn/rss.xml\","
            + "\"domains\":[\"lib.bupt.edu.cn\"],\"intervalMinutes\":60,\"maxBytes\":1048576},"
            + "\"idPolicy\":{\"stableId\":\"rss-digest\"}}]}";
    private static final String LOGIC_MANIFEST = "{"
            + "\"format\":\"bcpp.plugin.manifest\",\"formatVersion\":1,"
            + "\"id\":\"ddl-extractor\",\"name\":\"DDL Extractor\",\"version\":\"1.0.0\","
            + "\"kind\":\"logic\",\"entry\":\"main.js\",\"api\":{\"minApiVersion\":1},"
            + "\"minAppVersion\":\"0.9.1\",\"author\":{" + AUTHOR + "},"
            + "\"description\":\"Extract deadlines from notices.\","
            + "\"permissions\":[\"events.subscribe\"],"
            + "\"events\":{\"subscribe\":[\"notice.new\"]},"
            + "\"hooks\":{\"onEvent\":true}}";
    private static final String AI_MANIFEST = LOGIC_MANIFEST
            .replace("\"id\":\"ddl-extractor\"", "\"id\":\"ddl-ai\"")
            .replace("\"permissions\":[\"events.subscribe\"]",
                    "\"permissions\":[\"events.subscribe\",\"ai.invoke\"],\"ai\":{\"purposes\":[\"SUMMARY\"],\"dailyQuota\":5}");

    private static final String PAGES_MANIFEST = LOGIC_MANIFEST
            .replace("\"id\":\"ddl-extractor\"", "\"id\":\"calendar-page\"")
            .replace("\"permissions\":[\"events.subscribe\"]",
                    "\"permissions\":[\"events.subscribe\",\"ui.pages\"]")
            .replace("\"hooks\":{\"onEvent\":true}",
                    "\"hooks\":{\"onEvent\":true},\"ui\":{\"pages\":["
                    + "{\"id\":\"calendar\",\"title\":\"Calendar\",\"entry\":\"assets/index.html\"}]}");

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checked++; }
    private static void rejects(String text, String message) {
        try { PluginManifestParser.parse(text); }
        catch (IllegalArgumentException expected) { checked++; return; }
        throw new AssertionError(message);
    }
    private static String repeat(char c, int count) { char[] text = new char[count]; java.util.Arrays.fill(text, c); return new String(text); }

    public static void main(String[] args) {
        // M01: minimal source manifest accepted.
        PluginManifestParser.Result source = PluginManifestParser.parse(SOURCE_MANIFEST);
        check(source.manifest != null && source.manifest.id.equals("lib-notices"), "M01 minimal source manifest rejected");
        check(source.warnings.isEmpty(), "M01 valid manifest produced warnings");
        check(source.manifest.sources.get(0).fetch.maxBytes == 1048576, "M01 declared maxBytes lost");
        // M02: logic manifests must declare entry and hooks.
        rejects(LOGIC_MANIFEST.replace("\"entry\":\"main.js\",", ""), "M02 logic manifest without entry accepted");
        rejects(LOGIC_MANIFEST.replace(",\"hooks\":{\"onEvent\":true}", ""), "M02 logic manifest without hooks accepted");
        PluginManifestParser.Result logic = PluginManifestParser.parse(LOGIC_MANIFEST);
        check(logic.manifest.id.equals("ddl-extractor"), "M02 valid logic manifest rejected");
        // M03: unknown top-level keys rejected (whitelist parsing).
        rejects(SOURCE_MANIFEST.replace("\"permissions\"", "\"hacks\":true,\"permissions\""), "M03 unknown top-level key accepted");
        // M04: malformed plugin ids rejected.
        rejects(SOURCE_MANIFEST.replace("\"id\":\"lib-notices\"", "\"id\":\"Bad_ID\""), "M04 uppercase id accepted");
        rejects(SOURCE_MANIFEST.replace("\"id\":\"lib-notices\"", "\"id\":\"lib-plugin\""), "M04 id ending with -plugin accepted");
        rejects(SOURCE_MANIFEST.replace("\"id\":\"lib-notices\"", "\"id\":\"ab\""), "M04 short id accepted");
        // M05: legacy format alias still parses, with a migration warning.
        PluginManifestParser.Result legacy = PluginManifestParser.parse(
                SOURCE_MANIFEST.replace("bcpp.plugin.manifest", "campusreader-plugin"));
        check(legacy.manifest != null && !legacy.warnings.isEmpty(), "M05 legacy alias accepted without warning");
        // M06: ai block requires the ai.invoke permission.
        rejects(AI_MANIFEST.replace(",\"ai.invoke\"", ""), "M06 ai block without ai.invoke accepted");
        PluginManifestParser.Result ai = PluginManifestParser.parse(AI_MANIFEST);
        check(ai.manifest.id.equals("ddl-ai"), "M06 valid ai manifest rejected");
        // M07/M08: portal blacklist hosts and non-HTTPS fetch URLs rejected.
        rejects(SOURCE_MANIFEST.replace("lib.bupt.edu.cn", "my.bupt.edu.cn"), "M07 portal host my.bupt.edu.cn accepted");
        rejects(SOURCE_MANIFEST.replace("lib.bupt.edu.cn", "vpn.bupt.edu.cn"), "M07 portal host vpn.bupt.edu.cn accepted");
        rejects(SOURCE_MANIFEST.replace("lib.bupt.edu.cn", "x.auth.bupt.edu.cn"), "M07 portal subdomain accepted");
        rejects(SOURCE_MANIFEST.replace("https://lib.bupt.edu.cn", "http://lib.bupt.edu.cn"), "M08 non-HTTPS fetch url accepted");
        // M09: manifests larger than 16 KiB rejected before field validation.
        String oversized = SOURCE_MANIFEST.replace("Campus library announcements via RSS.",
                "Campus library announcements via RSS. " + repeat('a', PluginContract.MAX_MANIFEST_BYTES));
        rejects(oversized, "M09 oversized manifest accepted");
        try { PluginManifestParser.parse(oversized.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            throw new AssertionError("M09 oversized byte manifest accepted"); }
        catch (IllegalArgumentException expected) { checked++; }
        // M10: refresh interval below 15 minutes rejected.
        rejects(SOURCE_MANIFEST.replace("\"intervalMinutes\":60", "\"intervalMinutes\":14"), "M10 interval below 15 minutes accepted");
        rejects(SOURCE_MANIFEST.replace("\"intervalMinutes\":60", "\"intervalMinutes\":1441"), "M10 interval above 1440 minutes accepted");
        // M11-M13: hooks accept a boolean flag or an explicit function name (D-14).
        String q = String.valueOf((char) 34);
        PluginManifestParser.Result boolHooks = PluginManifestParser.parse(LOGIC_MANIFEST);
        check("onEvent".equals(boolHooks.manifest.hooks.onEvent),
                "M11 boolean hook did not normalize to the default name");
        PluginManifestParser.Result namedHooks = PluginManifestParser.parse(
                LOGIC_MANIFEST.replace("true", q + "handleNotice" + q));
        check("handleNotice".equals(namedHooks.manifest.hooks.onEvent), "M11 named hook lost");
        check(namedHooks.manifest.toJson().contains(q + "onEvent" + q + ":" + q + "handleNotice" + q),
                "M11 canonical writer dropped the hook name");
        rejects(LOGIC_MANIFEST.replace("true", q + "has space" + q),
                "M12 hook with an invalid function name accepted");
        rejects(LOGIC_MANIFEST.replace("true", "42"), "M12 numeric hook accepted");
        rejects(LOGIC_MANIFEST.replace("true", "false"), "M13 hooks with every hook disabled accepted");
        // M14: ui.pages manifest accepted; page declarations survive the canonical writer.
        PluginManifestParser.Result paged = PluginManifestParser.parse(PAGES_MANIFEST);
        check(paged.manifest.ui != null && paged.manifest.ui.pages != null
                && paged.manifest.ui.pages.size() == 1, "M14 valid ui.pages manifest rejected");
        PluginManifest.PageDecl page = paged.manifest.ui.pages.get(0);
        check("calendar".equals(page.id) && "Calendar".equals(page.title)
                && "assets/index.html".equals(page.entry), "M14 page declaration degraded");
        String pagesJson = paged.manifest.toJson();
        check(pagesJson.contains("\"pages\":[{\"id\":\"calendar\""),
                "M14 canonical writer dropped the page");
        check(PluginManifestParser.parse(pagesJson).manifest.ui.pages.size() == 1,
                "M14 written page manifest did not round-trip");
        rejects(PAGES_MANIFEST.replace(
                "[{\"id\":\"calendar\",\"title\":\"Calendar\",\"entry\":\"assets/index.html\"}]", "[]"),
                "M14 empty pages array accepted");
        // M15: declaring pages requires the ui.pages permission.
        rejects(PAGES_MANIFEST.replace("\"permissions\":[\"events.subscribe\",\"ui.pages\"]",
                "\"permissions\":[\"events.subscribe\"]"), "M15 ui.pages without permission accepted");
        // M16: unknown keys inside the ui section or a page object rejected.
        rejects(PAGES_MANIFEST.replace("\"ui\":{\"pages\"", "\"ui\":{\"widgets\":true,\"pages\""),
                "M16 unknown ui key accepted");
        rejects(PAGES_MANIFEST.replace("\"entry\":\"assets/index.html\"",
                "\"entry\":\"assets/index.html\",\"style\":\"x\""),
                "M16 unknown page key accepted");
        // M17: page ids follow the plugin-style pattern.
        rejects(PAGES_MANIFEST.replace("\"id\":\"calendar\"", "\"id\":\"Calendar\""),
                "M17 uppercase page id accepted");
        rejects(PAGES_MANIFEST.replace("\"id\":\"calendar\"", "\"id\":\"1calendar\""),
                "M17 digit-leading page id accepted");
        // M18: entries must be relative assets/ paths.
        rejects(PAGES_MANIFEST.replace("assets/index.html", "index.html"),
                "M18 entry outside assets/ accepted");
        rejects(PAGES_MANIFEST.replace("assets/index.html", "/assets/index.html"),
                "M18 absolute entry accepted");
        // M19: parent-directory traversal in entries rejected.
        rejects(PAGES_MANIFEST.replace("assets/index.html", "assets/../index.html"),
                "M19 entry with .. accepted");
        rejects(PAGES_MANIFEST.replace("assets/index.html", "assets/a/../index.html"),
                "M19 nested entry with .. accepted");
        // M20: at most six pages.
        StringBuilder seven = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            if (i > 0) {
                seven.append(',');
            }
            seven.append("{\"id\":\"p").append(i).append("\",\"title\":\"P").append(i)
                    .append("\",\"entry\":\"assets/p").append(i).append(".html\"}");
        }
        rejects(PAGES_MANIFEST.replace(
                "{\"id\":\"calendar\",\"title\":\"Calendar\",\"entry\":\"assets/index.html\"}",
                seven.toString()), "M20 seven pages accepted");
        // M21: page ids are unique.
        rejects(PAGES_MANIFEST.replace(
                "{\"id\":\"calendar\",\"title\":\"Calendar\",\"entry\":\"assets/index.html\"}",
                "{\"id\":\"calendar\",\"title\":\"Calendar\",\"entry\":\"assets/index.html\"},"
                + "{\"id\":\"calendar\",\"title\":\"Other\",\"entry\":\"assets/other.html\"}"),
                "M21 duplicate page id accepted");
        // M22: CHAT is a declared AI purpose (ui.pages chat page).
        PluginManifestParser.Result chat = PluginManifestParser.parse(AI_MANIFEST.replace(
                "\"purposes\":[\"SUMMARY\"]", "\"purposes\":[\"SUMMARY\",\"CHAT\"]"));
        check(chat.manifest.ai.purposes.contains("CHAT"), "M22 CHAT purpose lost");
        check(chat.manifest.toJson().contains("\"CHAT\""), "M22 canonical writer dropped CHAT");
        // Contract: blacklist helper stays exact, never spoofable by suffix.
        check(PluginContract.isBlacklistedHost("lib.bupt.edu.cn") == false, "Blacklist swallowed non-portal host");
        check(PluginContract.isBlacklistedHost("my.bupt.edu.cn.evil.example") == false, "Blacklist matched suffix spoof");
        // Roundtrip: platform writer always emits the canonical format string.
        String canonical = source.manifest.toJson();
        check(canonical.contains("\"format\":\"bcpp.plugin.manifest\""), "Canonical manifest lost format literal");
        PluginManifestParser.Result roundtrip = PluginManifestParser.parse(canonical);
        check(roundtrip.manifest.id.equals("lib-notices") && roundtrip.warnings.isEmpty(), "Manifest roundtrip degraded");
        // BOM rejection on both entry points.
        rejects("\ufeff" + SOURCE_MANIFEST, "String BOM accepted");
        byte[] manifestBytes = SOURCE_MANIFEST.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] bomBytes = new byte[3 + manifestBytes.length];
        bomBytes[0] = (byte) 0xEF; bomBytes[1] = (byte) 0xBB; bomBytes[2] = (byte) 0xBF;
        System.arraycopy(manifestBytes, 0, bomBytes, 3, manifestBytes.length);
        try { PluginManifestParser.parse(bomBytes); throw new AssertionError("Byte BOM accepted"); }
        catch (IllegalArgumentException expected) { checked++; }
        System.out.println("plugin manifest checks passed: " + checked);
    }
}
