package org.campusreader.plugin;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.campusreader.plugin.PluginManifest.Api;
import org.campusreader.plugin.PluginManifest.AiDecl;
import org.campusreader.plugin.PluginManifest.Author;
import org.campusreader.plugin.PluginManifest.DetailSection;
import org.campusreader.plugin.PluginManifest.EventsDecl;
import org.campusreader.plugin.PluginManifest.FetchDecl;
import org.campusreader.plugin.PluginManifest.Hooks;
import org.campusreader.plugin.PluginManifest.IdPolicyDecl;
import org.campusreader.plugin.PluginManifest.PageDecl;
import org.campusreader.plugin.PluginManifest.ScheduleTask;
import org.campusreader.plugin.PluginManifest.SettingField;
import org.campusreader.plugin.PluginManifest.SourceDecl;
import org.campusreader.plugin.PluginManifest.UiDecl;

/**
 * Strict BCPP v1 manifest parser: whitelist keys, exact types, size caps, cross-field rules,
 * and the portal-domain blacklist. Everything not explicitly allowed is rejected.
 */
public final class PluginManifestParser {
    private static final String[] TOP_KEYS = {"format", "formatVersion", "id", "name", "version",
            "kind", "engine", "entry", "api", "minAppVersion", "author", "description", "homepage",
            "license", "permissions", "sources", "events", "ai", "schedule", "ui", "hooks"};
    private static final String[] API_KEYS = {"minApiVersion"};
    private static final String[] AUTHOR_KEYS = {"name", "fingerprint", "url"};
    private static final String[] SOURCE_KEYS = {"sourceId", "label", "fetch", "idPolicy"};
    private static final String[] FETCH_KEYS = {"type", "url", "domains", "intervalMinutes", "wifiOnly", "maxBytes"};
    private static final String[] ID_POLICY_KEYS = {"stableId"};
    private static final String[] EVENTS_KEYS = {"subscribe", "emit"};
    private static final String[] AI_KEYS = {"purposes", "dailyQuota"};
    private static final String[] TASK_KEYS = {"taskId", "periodMinutes", "wifiOnly", "charging"};
    private static final String[] UI_KEYS = {"badges", "detailSections", "settingsSchema", "pages"};
    private static final String[] SECTION_KEYS = {"id", "title", "type"};
    private static final String[] PAGE_KEYS = {"id", "title", "entry"};
    private static final String[] SETTING_KEYS = {"key", "type", "min", "max", "default", "options"};
    private static final String[] HOOK_KEYS = {"onLoad", "onEvent", "onTask", "onUnload"};
    private static final String[] AI_PURPOSES = {"SUMMARY", "CLASSIFY", "RELEVANCE", "EXTRACT", "CHAT"};
    private static final String[] SECTION_TYPES = {"text", "keyvalue"};
    private static final String[] SETTING_TYPES = {"boolean", "integer", "string", "enum"};
    private static final String FETCH_TYPE_RSS = "rss";
    private static final String STABLE_ID_RSS_DIGEST = "rss-digest";
    private static final int DEFAULT_MAX_BYTES = 2097152;
    private static final int MAX_TASK_PERIOD_MINUTES = 14400;
    private static final int MAX_PAGES = 6;
    private static final String PAGE_ENTRY = "^assets/([A-Za-z0-9._-]+/)*[A-Za-z0-9._-]+\\.html$";

    private PluginManifestParser() {
    }

    public static final class Result {
        public final PluginManifest manifest;
        public final List<String> warnings;

        Result(PluginManifest manifest, List<String> warnings) {
            this.manifest = manifest;
            this.warnings = warnings;
        }
    }

    /** Parses raw manifest bytes: size cap, BOM rejection, strict UTF-8, then JSON rules. */
    public static Result parse(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("manifest: null input");
        }
        if (bytes.length > PluginContract.MAX_MANIFEST_BYTES) {
            throw new IllegalArgumentException("manifest: larger than "
                    + PluginContract.MAX_MANIFEST_BYTES + " bytes");
        }
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            throw new IllegalArgumentException("manifest: UTF-8 BOM not allowed");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException malformed) {
            throw new IllegalArgumentException("manifest: invalid UTF-8");
        }
        return parse(text);
    }

    public static Result parse(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("manifest: empty input");
        }
        if (text.charAt(0) == '\ufeff') {
            throw new IllegalArgumentException("manifest: UTF-8 BOM not allowed");
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > PluginContract.MAX_MANIFEST_BYTES) {
            throw new IllegalArgumentException("manifest: larger than "
                    + PluginContract.MAX_MANIFEST_BYTES + " bytes");
        }
        Object root = StrictJson.parse(text);
        if (!(root instanceof Map)) {
            throw new IllegalArgumentException("manifest: root must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;
        return build(map);
    }

    private static Result build(Map<String, Object> map) {
        Fields f = new Fields(map, "manifest");
        f.rejectUnknown(TOP_KEYS);
        List<String> warnings = new ArrayList<String>();

        String format = f.str("format", 1, 64, true);
        if (PluginContract.MANIFEST_FORMAT.equals(format)) {
            // current format
        } else if (PluginContract.MANIFEST_FORMAT_LEGACY.equals(format)) {
            warnings.add("format 'campusreader-plugin' is deprecated; use '"
                    + PluginContract.MANIFEST_FORMAT + "'");
        } else {
            throw new IllegalArgumentException("manifest.format: unsupported value");
        }
        int formatVersion = f.intRange("formatVersion", PluginContract.MANIFEST_FORMAT_VERSION,
                PluginContract.MANIFEST_FORMAT_VERSION, true, false);

        String id = f.str("id", 3, 32, true);
        if (!PluginContract.isValidPluginId(id) || id.endsWith("-plugin")) {
            throw new IllegalArgumentException("manifest.id: rejected by pattern");
        }
        String name = f.str("name", 1, 40, true);
        String version = f.str("version", 5, 32, true);
        if (!PluginContract.isValidSemver(version)) {
            throw new IllegalArgumentException("manifest.version: rejected by pattern");
        }
        PluginKind kind = PluginKind.fromWire(f.str("kind", 1, 16, true));
        if (kind == null) {
            throw new IllegalArgumentException("manifest.kind: unknown value");
        }
        EngineKind engine = null;
        if (f.has("engine")) {
            engine = EngineKind.fromWire(f.str("engine", 1, 16, true));
            if (engine == null) {
                throw new IllegalArgumentException("manifest.engine: unknown value");
            }
        }
        String entry = f.str("entry", 1, 64, false);

        Fields apiFields = new Fields(f.object("api", true), "manifest.api");
        apiFields.rejectUnknown(API_KEYS);
        Api api = new Api(apiFields.intRange("minApiVersion", 1, Integer.MAX_VALUE, true, false));

        String minAppVersion = f.str("minAppVersion", 5, 32, true);
        if (!PluginContract.isValidSemver(minAppVersion)) {
            throw new IllegalArgumentException("manifest.minAppVersion: rejected by pattern");
        }
        Fields authorFields = new Fields(f.object("author", true), "manifest.author");
        authorFields.rejectUnknown(AUTHOR_KEYS);
        String fingerprint = authorFields.str("fingerprint", 64, 64, true);
        if (!fingerprint.matches(PluginContract.FINGERPRINT)) {
            throw new IllegalArgumentException("manifest.author.fingerprint: rejected by pattern");
        }
        Author author = new Author(authorFields.str("name", 1, 40, true), fingerprint,
                httpsUrl(authorFields, "url"));

        String description = f.str("description", 1, 600, true);
        String homepage = httpsUrl(f, "homepage");
        String license = f.str("license", 1, 64, false);

        List<Object> permissionWires = f.array("permissions", 12, true);
        if (permissionWires.isEmpty()) {
            throw new IllegalArgumentException("manifest.permissions: must not be empty");
        }
        Set<String> seen = new HashSet<String>();
        List<PluginPermission> permissions = new ArrayList<PluginPermission>();
        for (Object wire : permissionWires) {
            String value = f.strValue(wire, "manifest.permissions[]");
            PluginPermission permission = PluginPermission.fromWire(value);
            if (permission == null) {
                throw new IllegalArgumentException("manifest.permissions[]: unknown permission " + value);
            }
            if (!seen.add(value)) {
                throw new IllegalArgumentException("manifest.permissions[]: duplicate " + value);
            }
            permissions.add(permission);
        }

        boolean hasSourceRegister = permissions.contains(PluginPermission.SOURCE_REGISTER);
        List<SourceDecl> sources = null;
        if (kind == PluginKind.SOURCE) {
            if (!hasSourceRegister) {
                throw new IllegalArgumentException("manifest: source plugins require source.register");
            }
            sources = readSources(f, id);
        } else if (f.has("sources")) {
            throw new IllegalArgumentException("manifest.sources: only source plugins may declare sources");
        }

        EventsDecl events = readEvents(f, id, permissions);
        AiDecl ai = readAi(f, permissions);
        List<ScheduleTask> schedule = readSchedule(f, permissions);
        UiDecl ui = readUi(f, permissions);

        Hooks hooks = null;
        if (kind == PluginKind.LOGIC) {
            if (entry == null) {
                throw new IllegalArgumentException("manifest.entry: required for logic plugins");
            }
            Fields hookFields = new Fields(f.object("hooks", true), "manifest.hooks");
            hookFields.rejectUnknown(HOOK_KEYS);
            hooks = new Hooks(hookFields.hook("onLoad"), hookFields.hook("onEvent"),
                    hookFields.hook("onTask"), hookFields.hook("onUnload"));
            if (hooks.onLoad == null && hooks.onEvent == null && hooks.onTask == null
                    && hooks.onUnload == null) {
                throw new IllegalArgumentException("manifest.hooks: logic plugins require at least one hook");
            }
        } else {
            if (entry != null) {
                throw new IllegalArgumentException("manifest.entry: only logic plugins may declare entry");
            }
            if (f.has("hooks")) {
                throw new IllegalArgumentException("manifest.hooks: only logic plugins may declare hooks");
            }
        }

        PluginManifest manifest = PluginManifest.builder()
                .id(id).name(name).version(version).kind(kind).engine(engine).entry(entry)
                .api(api).minAppVersion(minAppVersion).author(author).description(description)
                .homepage(homepage).license(license).permissions(permissions).sources(sources)
                .events(events).ai(ai).schedule(schedule).ui(ui).hooks(hooks)
                .build();
        return new Result(manifest, warnings);
    }

    private static String httpsUrl(Fields f, String key) {
        String url = f.str(key, 8, 2048, false);
        if (url == null) {
            return null;
        }
        if (!PluginContract.isValidHttpsUrl(url)) {
            throw new IllegalArgumentException(key + ": must be a plain https URL on port 443");
        }
        return url;
    }

    private static List<SourceDecl> readSources(Fields f, String pluginId) {
        List<Object> items = f.array("sources", 8, true);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("manifest.sources: must not be empty");
        }
        Set<String> seenIds = new HashSet<String>();
        List<SourceDecl> sources = new ArrayList<SourceDecl>();
        for (Object item : items) {
            Fields s = new Fields(f.objectValue(item, "manifest.sources[]"), "manifest.sources[]");
            s.rejectUnknown(SOURCE_KEYS);
            String sourceId = s.str("sourceId", 2, 32, true);
            if (!PluginContract.isValidSourceId(sourceId) || !seenIds.add(sourceId)) {
                throw new IllegalArgumentException("manifest.sources[].sourceId: rejected or duplicate");
            }
            String label = s.str("label", 1, 40, true);
            Fields fetch = new Fields(s.object("fetch", true), "manifest.sources[].fetch");
            fetch.rejectUnknown(FETCH_KEYS);
            String type = fetch.str("type", 1, 16, true);
            if (!FETCH_TYPE_RSS.equals(type)) {
                throw new IllegalArgumentException("manifest.sources[].fetch.type: only rss is supported");
            }
            String url = fetch.str("url", 8, 2048, true);
            if (!PluginContract.isValidHttpsUrl(url)) {
                throw new IllegalArgumentException("manifest.sources[].fetch.url: must be https on port 443");
            }
            List<Object> domainWires = fetch.array("domains", 4, true);
            List<String> domains = new ArrayList<String>();
            for (Object domainWire : domainWires) {
                String domain = f.strValue(domainWire, "manifest.sources[].fetch.domains[]");
                if (!PluginContract.isValidDomain(domain) || !domain.matches(".*[a-z].*")
                        || domain.endsWith(".")) {
                    throw new IllegalArgumentException("manifest.sources[].fetch.domains[]: bad domain");
                }
                if (PluginContract.isBlacklistedHost(domain)) {
                    throw new IllegalArgumentException("manifest.sources[].fetch.domains[]: portal host forbidden");
                }
                domains.add(domain);
            }
            int intervalMinutes = fetch.intRange("intervalMinutes", 15, 1440, true, false);
            boolean wifiOnly = Boolean.TRUE.equals(fetch.bool("wifiOnly", false));
            int maxBytes = fetch.intRange("maxBytes", 1, 5242880, false, false);
            if (!fetch.has("maxBytes")) {
                maxBytes = DEFAULT_MAX_BYTES;
            }
            Fields idPolicy = new Fields(s.object("idPolicy", true), "manifest.sources[].idPolicy");
            idPolicy.rejectUnknown(ID_POLICY_KEYS);
            String stableId = idPolicy.str("stableId", 1, 64, true);
            if (!STABLE_ID_RSS_DIGEST.equals(stableId)) {
                throw new IllegalArgumentException("manifest.sources[].idPolicy.stableId: unknown policy");
            }
            sources.add(new SourceDecl(sourceId, label,
                    new FetchDecl(type, url, domains, intervalMinutes, wifiOnly, maxBytes),
                    new IdPolicyDecl(stableId)));
        }
        return sources;
    }

    private static EventsDecl readEvents(Fields f, String pluginId, List<PluginPermission> permissions) {
        if (!f.has("events")) {
            return null;
        }
        Fields e = new Fields(f.object("events", true), "manifest.events");
        e.rejectUnknown(EVENTS_KEYS);
        List<String> subscribe = null;
        if (e.has("subscribe")) {
            subscribe = strings(e.array("subscribe", 8, true), "manifest.events.subscribe[]", true);
            if (!subscribe.isEmpty() && !permissions.contains(PluginPermission.EVENTS_SUBSCRIBE)) {
                throw new IllegalArgumentException("manifest: events.subscribe requires events.subscribe permission");
            }
        }
        List<String> emit = null;
        if (e.has("emit")) {
            emit = strings(e.array("emit", 8, true), "manifest.events.emit[]", true);
            for (String type : emit) {
                if (!PluginEventType.isValidCustom(type, pluginId)) {
                    throw new IllegalArgumentException("manifest.events.emit[]: must be plugin:" + pluginId + ":<name>");
                }
            }
        }
        if (subscribe == null && emit == null) {
            throw new IllegalArgumentException("manifest.events: must declare subscribe or emit");
        }
        return new EventsDecl(subscribe, emit);
    }

    private static AiDecl readAi(Fields f, List<PluginPermission> permissions) {
        if (!f.has("ai")) {
            return null;
        }
        Fields a = new Fields(f.object("ai", true), "manifest.ai");
        a.rejectUnknown(AI_KEYS);
        List<String> purposes = strings(a.array("purposes", 4, true), "manifest.ai.purposes[]", true);
        Set<String> seen = new HashSet<String>(purposes);
        if (seen.size() != purposes.size()) {
            throw new IllegalArgumentException("manifest.ai.purposes[]: duplicate purpose");
        }
        for (String purpose : purposes) {
            if (!Arrays.asList(AI_PURPOSES).contains(purpose)) {
                throw new IllegalArgumentException("manifest.ai.purposes[]: unknown purpose " + purpose);
            }
        }
        int dailyQuota = a.intRange("dailyQuota", 1, 100, true, false);
        if (!permissions.contains(PluginPermission.AI_INVOKE)) {
            throw new IllegalArgumentException("manifest: ai section requires ai.invoke permission");
        }
        return new AiDecl(purposes, dailyQuota);
    }

    private static List<ScheduleTask> readSchedule(Fields f, List<PluginPermission> permissions) {
        if (!f.has("schedule")) {
            return null;
        }
        List<Object> items = f.array("schedule", 4, true);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("manifest.schedule: must not be empty");
        }
        if (!permissions.contains(PluginPermission.SCHEDULE_CREATE)) {
            throw new IllegalArgumentException("manifest: schedule requires schedule.create permission");
        }
        List<ScheduleTask> tasks = new ArrayList<ScheduleTask>();
        for (Object item : items) {
            Fields t = new Fields(f.objectValue(item, "manifest.schedule[]"), "manifest.schedule[]");
            t.rejectUnknown(TASK_KEYS);
            String taskId = t.str("taskId", 2, 32, true);
            if (!PluginContract.isValidTaskId(taskId)) {
                throw new IllegalArgumentException("manifest.schedule[].taskId: rejected by pattern");
            }
            int periodMinutes = t.intRange("periodMinutes", 15, MAX_TASK_PERIOD_MINUTES, true, false);
            tasks.add(new ScheduleTask(taskId, periodMinutes,
                    Boolean.TRUE.equals(t.bool("wifiOnly", false)),
                    Boolean.TRUE.equals(t.bool("charging", false))));
        }
        return tasks;
    }

    private static UiDecl readUi(Fields f, List<PluginPermission> permissions) {
        if (!f.has("ui")) {
            return null;
        }
        Fields u = new Fields(f.object("ui", true), "manifest.ui");
        u.rejectUnknown(UI_KEYS);
        if (!u.has("badges") && !u.has("detailSections") && !u.has("settingsSchema")
                && !u.has("pages")) {
            throw new IllegalArgumentException("manifest.ui: must declare at least one extension");
        }
        Boolean badges = u.bool("badges", false);
        if (Boolean.TRUE.equals(badges) && !permissions.contains(PluginPermission.UI_BADGES)) {
            throw new IllegalArgumentException("manifest: ui.badges requires ui.badges permission");
        }
        List<DetailSection> sections = null;
        if (u.has("detailSections")) {
            sections = new ArrayList<DetailSection>();
            for (Object item : u.array("detailSections", 3, true)) {
                Fields s = new Fields(f.objectValue(item, "manifest.ui.detailSections[]"),
                        "manifest.ui.detailSections[]");
                s.rejectUnknown(SECTION_KEYS);
                String id = s.str("id", 1, 32, true);
                if (!id.matches("^[a-z][a-z0-9-]{0,31}$")) {
                    throw new IllegalArgumentException("manifest.ui.detailSections[].id: rejected by pattern");
                }
                String type = s.str("type", 1, 16, true);
                if (!Arrays.asList(SECTION_TYPES).contains(type)) {
                    throw new IllegalArgumentException("manifest.ui.detailSections[].type: unknown type");
                }
                sections.add(new DetailSection(id, s.str("title", 1, 24, true), type));
            }
            if (!sections.isEmpty() && !permissions.contains(PluginPermission.UI_DETAIL_SECTIONS)) {
                throw new IllegalArgumentException("manifest: ui.detailSections requires ui.detailSections permission");
            }
        }
        List<SettingField> settings = null;
        if (u.has("settingsSchema")) {
            settings = new ArrayList<SettingField>();
            Set<String> seenKeys = new HashSet<String>();
            for (Object item : u.array("settingsSchema", 12, true)) {
                Fields s = new Fields(f.objectValue(item, "manifest.ui.settingsSchema[]"),
                        "manifest.ui.settingsSchema[]");
                s.rejectUnknown(SETTING_KEYS);
                String key = s.str("key", 1, 32, true);
                if (!PluginContract.isValidSettingKey(key) || !seenKeys.add(key)) {
                    throw new IllegalArgumentException("manifest.ui.settingsSchema[].key: rejected or duplicate");
                }
                String type = s.str("type", 1, 16, true);
                if (!Arrays.asList(SETTING_TYPES).contains(type)) {
                    throw new IllegalArgumentException("manifest.ui.settingsSchema[].type: unknown type");
                }
                Long min = s.num("min", false);
                Long max = s.num("max", false);
                if ((min != null || max != null) && !"integer".equals(type)) {
                    throw new IllegalArgumentException("manifest.ui.settingsSchema[]: min/max only for integer");
                }
                Object defaultValue = s.raw("default", false);
                List<String> options = null;
                if (s.has("options")) {
                    options = strings(s.array("options", 16, true), "manifest.ui.settingsSchema[].options[]", true);
                }
                if ("enum".equals(type)) {
                    if (options == null || options.isEmpty()) {
                        throw new IllegalArgumentException("manifest.ui.settingsSchema[]: enum requires options");
                    }
                    if (defaultValue != null && !options.contains(defaultValue)) {
                        throw new IllegalArgumentException("manifest.ui.settingsSchema[]: default not in options");
                    }
                }
                if (defaultValue != null) {
                    boolean ok = ("boolean".equals(type) && defaultValue instanceof Boolean)
                            || ("integer".equals(type) && defaultValue instanceof Long)
                            || (("string".equals(type) || "enum".equals(type))
                                    && defaultValue instanceof String);
                    if (!ok) {
                        throw new IllegalArgumentException("manifest.ui.settingsSchema[]: default type mismatch");
                    }
                }
                settings.add(new SettingField(key, type, min, max, defaultValue, options));
            }
            if (!settings.isEmpty() && !permissions.contains(PluginPermission.UI_SETTINGS)) {
                throw new IllegalArgumentException("manifest: ui.settingsSchema requires ui.settings permission");
            }
        }
        List<PageDecl> pages = null;
        if (u.has("pages")) {
            List<Object> items = u.array("pages", MAX_PAGES, true);
            if (items.isEmpty()) {
                throw new IllegalArgumentException("manifest.ui.pages: must not be empty");
            }
            pages = new ArrayList<PageDecl>();
            Set<String> seenPageIds = new HashSet<String>();
            for (Object item : items) {
                Fields p = new Fields(f.objectValue(item, "manifest.ui.pages[]"),
                        "manifest.ui.pages[]");
                p.rejectUnknown(PAGE_KEYS);
                String pageId = p.str("id", 1, 32, true);
                if (!pageId.matches("^[a-z][a-z0-9-]{0,31}$") || !seenPageIds.add(pageId)) {
                    throw new IllegalArgumentException("manifest.ui.pages[].id: rejected or duplicate");
                }
                String title = p.str("title", 1, 24, true);
                String entry = p.str("entry", 1, 160, true);
                if (!entry.matches(PAGE_ENTRY) || hasPageTraversal(entry)) {
                    throw new IllegalArgumentException("manifest.ui.pages[].entry: rejected by pattern");
                }
                pages.add(new PageDecl(pageId, title, entry));
            }
            if (!permissions.contains(PluginPermission.UI_PAGES)) {
                throw new IllegalArgumentException("manifest: ui.pages requires ui.pages permission");
            }
        }
        return new UiDecl(badges, sections, settings, pages);
    }

    /** Rejects "." / ".." path segments even though the entry pattern can match them as names. */
    private static boolean hasPageTraversal(String entry) {
        String[] segments = entry.split("/");
        for (String segment : segments) {
            if (".".equals(segment) || "..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> strings(List<Object> items, String path, boolean nonEmpty) {
        List<String> values = new ArrayList<String>();
        for (Object item : items) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException(path + ": must be strings");
            }
            values.add((String) item);
        }
        if (nonEmpty && values.isEmpty()) {
            throw new IllegalArgumentException(path + ": must not be empty");
        }
        return values;
    }

    /** Typed accessor helpers; every failure names the offending path. */
    private static final class Fields {
        private final Map<String, Object> map;
        private final String prefix;

        Fields(Map<String, Object> map, String prefix) {
            this.map = map;
            this.prefix = prefix;
        }

        boolean has(String key) {
            return map.containsKey(key);
        }

        void rejectUnknown(String[] allowed) {
            for (String key : map.keySet()) {
                if (!Arrays.asList(allowed).contains(key)) {
                    throw new IllegalArgumentException(prefix + "." + key + ": unknown key");
                }
            }
        }

        String str(String key, int minLength, int maxLength, boolean required) {
            Object value = map.get(key);
            if (value == null) {
                if (required) {
                    throw new IllegalArgumentException(prefix + "." + key + ": required");
                }
                return null;
            }
            return strValue(value, prefix + "." + key, minLength, maxLength);
        }

        String strValue(Object value, String path) {
            return strValue(value, path, 0, Integer.MAX_VALUE);
        }

        private String strValue(Object value, String path, int minLength, int maxLength) {
            if (!(value instanceof String)) {
                throw new IllegalArgumentException(path + ": must be a string");
            }
            String text = (String) value;
            if (text.length() < minLength || text.length() > maxLength) {
                throw new IllegalArgumentException(path + ": length out of range");
            }
            return text;
        }

        Long num(String key, boolean required) {
            Object value = map.get(key);
            if (value == null) {
                if (required) {
                    throw new IllegalArgumentException(prefix + "." + key + ": required");
                }
                return null;
            }
            if (!(value instanceof Long)) {
                throw new IllegalArgumentException(prefix + "." + key + ": must be an integer");
            }
            return (Long) value;
        }

        int intRange(String key, long min, long max, boolean required, boolean allowZero) {
            Long value = num(key, required);
            if (value == null) {
                return 0;
            }
            if (value < min || value > max) {
                throw new IllegalArgumentException(prefix + "." + key + ": out of range " + min + ".." + max);
            }
            return value.intValue();
        }

        Boolean bool(String key, boolean required) {
            Object value = map.get(key);
            if (value == null) {
                if (required) {
                    throw new IllegalArgumentException(prefix + "." + key + ": required");
                }
                return null;
            }
            if (!(value instanceof Boolean)) {
                throw new IllegalArgumentException(prefix + "." + key + ": must be a boolean");
            }
            return (Boolean) value;
        }

        /**
         * Reads one lifecycle hook (BCPP/Manifest v1, D-14): {@code true} means the default
         * function name ({@code onLoad}, {@code onEvent}, ...), a string names a custom function,
         * {@code false} or an absent key means the hook is not implemented.
         */
        String hook(String key) {
            Object value = map.get(key);
            if (value == null) {
                return null;
            }
            if (value instanceof Boolean) {
                return ((Boolean) value) ? key : null;
            }
            if (!(value instanceof String)) {
                throw new IllegalArgumentException(
                        prefix + "." + key + ": must be a boolean or a function name");
            }
            String name = (String) value;
            if (!isHookName(name)) {
                throw new IllegalArgumentException(prefix + "." + key + ": invalid function name");
            }
            return name;
        }

        private static boolean isHookName(String name) {
            if (name.isEmpty() || name.length() > 64) {
                return false;
            }
            char first = name.charAt(0);
            if (!(first == '_' || first == '$' || (first >= 'A' && first <= 'Z')
                    || (first >= 'a' && first <= 'z'))) {
                return false;
            }
            for (int i = 1; i < name.length(); i++) {
                char c = name.charAt(i);
                boolean ok = c == '_' || c == '$' || (c >= '0' && c <= '9')
                        || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
                if (!ok) {
                    return false;
                }
            }
            return true;
        }

        List<Object> array(String key, int maxItems, boolean required) {
            Object value = map.get(key);
            if (value == null) {
                if (required) {
                    throw new IllegalArgumentException(prefix + "." + key + ": required");
                }
                return null;
            }
            if (!(value instanceof List)) {
                throw new IllegalArgumentException(prefix + "." + key + ": must be an array");
            }
            List<Object> items = (List<Object>) value;
            if (items.size() > maxItems) {
                throw new IllegalArgumentException(prefix + "." + key + ": more than " + maxItems + " items");
            }
            return items;
        }

        Map<String, Object> object(String key, boolean required) {
            Object value = map.get(key);
            if (value == null) {
                if (required) {
                    throw new IllegalArgumentException(prefix + "." + key + ": required");
                }
                return null;
            }
            return objectValue(value, prefix + "." + key);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> objectValue(Object value, String path) {
            if (!(value instanceof Map)) {
                throw new IllegalArgumentException(path + ": must be an object");
            }
            return (Map<String, Object>) value;
        }

        Object raw(String key, boolean required) {
            Object value = map.get(key);
            if (value == null && required && !map.containsKey(key)) {
                throw new IllegalArgumentException(prefix + "." + key + ": required");
            }
            return value;
        }
    }
}
