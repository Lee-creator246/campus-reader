package org.campusreader.plugin;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable BCPP v1 plugin manifest. Constructed by {@link PluginManifestParser} from strict
 * JSON; {@link Builder} exists for host-side fixtures and tests. Serialization is canonical
 * JSON in schema order.
 */
public final class PluginManifest {
    public final String format;
    public final int formatVersion;
    public final String id;
    public final String name;
    public final String version;
    public final PluginKind kind;
    public final EngineKind engine;
    public final String entry;
    public final Api api;
    public final String minAppVersion;
    public final Author author;
    public final String description;
    public final String homepage;
    public final String license;
    public final List<PluginPermission> permissions;
    public final List<SourceDecl> sources;
    public final EventsDecl events;
    public final AiDecl ai;
    public final List<ScheduleTask> schedule;
    public final UiDecl ui;
    public final Hooks hooks;

    private PluginManifest(Builder builder) {
        this.format = PluginContract.MANIFEST_FORMAT;
        this.formatVersion = builder.formatVersion;
        this.id = builder.id;
        this.name = builder.name;
        this.version = builder.version;
        this.kind = builder.kind;
        this.engine = builder.engine;
        this.entry = builder.entry;
        this.api = builder.api;
        this.minAppVersion = builder.minAppVersion;
        this.author = builder.author;
        this.description = builder.description;
        this.homepage = builder.homepage;
        this.license = builder.license;
        this.permissions = builder.permissions;
        this.sources = builder.sources;
        this.events = builder.events;
        this.ai = builder.ai;
        this.schedule = builder.schedule;
        this.ui = builder.ui;
        this.hooks = builder.hooks;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int formatVersion = PluginContract.MANIFEST_FORMAT_VERSION;
        private String id;
        private String name;
        private String version;
        private PluginKind kind;
        private EngineKind engine;
        private String entry;
        private Api api;
        private String minAppVersion;
        private Author author;
        private String description;
        private String homepage;
        private String license;
        private List<PluginPermission> permissions;
        private List<SourceDecl> sources;
        private EventsDecl events;
        private AiDecl ai;
        private List<ScheduleTask> schedule;
        private UiDecl ui;
        private Hooks hooks;

        public Builder id(String value) { this.id = value; return this; }
        public Builder name(String value) { this.name = value; return this; }
        public Builder version(String value) { this.version = value; return this; }
        public Builder kind(PluginKind value) { this.kind = value; return this; }
        public Builder engine(EngineKind value) { this.engine = value; return this; }
        public Builder entry(String value) { this.entry = value; return this; }
        public Builder api(Api value) { this.api = value; return this; }
        public Builder minAppVersion(String value) { this.minAppVersion = value; return this; }
        public Builder author(Author value) { this.author = value; return this; }
        public Builder description(String value) { this.description = value; return this; }
        public Builder homepage(String value) { this.homepage = value; return this; }
        public Builder license(String value) { this.license = value; return this; }
        public Builder permissions(List<PluginPermission> value) { this.permissions = value; return this; }
        public Builder sources(List<SourceDecl> value) { this.sources = value; return this; }
        public Builder events(EventsDecl value) { this.events = value; return this; }
        public Builder ai(AiDecl value) { this.ai = value; return this; }
        public Builder schedule(List<ScheduleTask> value) { this.schedule = value; return this; }
        public Builder ui(UiDecl value) { this.ui = value; return this; }
        public Builder hooks(Hooks value) { this.hooks = value; return this; }

        public PluginManifest build() {
            if (id == null || name == null || version == null || kind == null || api == null
                    || minAppVersion == null || author == null || description == null || permissions == null) {
                throw new IllegalStateException("manifest builder: required field missing");
            }
            if (kind == PluginKind.LOGIC && (entry == null || hooks == null)) {
                throw new IllegalStateException("manifest builder: logic plugins require entry and hooks");
            }
            if (kind == PluginKind.SOURCE && sources == null) {
                throw new IllegalStateException("manifest builder: source plugins require sources");
            }
            return new PluginManifest(this);
        }
    }

    public String toJson() {
        StrictJson.Writer w = new StrictJson.Writer();
        w.beginObject();
        w.name("format").value(PluginContract.MANIFEST_FORMAT);
        w.name("formatVersion").value(formatVersion);
        w.name("id").value(id);
        w.name("name").value(name);
        w.name("version").value(version);
        w.name("kind").value(kind.wire());
        if (engine != null) {
            w.name("engine").value(engine.wire());
        }
        if (entry != null) {
            w.name("entry").value(entry);
        }
        w.name("api").beginObject().name("minApiVersion").value(api.minApiVersion).endObject();
        w.name("minAppVersion").value(minAppVersion);
        w.name("author").beginObject();
        w.name("name").value(author.name);
        w.name("fingerprint").value(author.fingerprint);
        if (author.url != null) {
            w.name("url").value(author.url);
        }
        w.endObject();
        w.name("description").value(description);
        if (homepage != null) {
            w.name("homepage").value(homepage);
        }
        if (license != null) {
            w.name("license").value(license);
        }
        w.name("permissions").beginArray();
        for (PluginPermission permission : permissions) {
            w.value(permission.wire());
        }
        w.endArray();
        if (sources != null) {
            w.name("sources").beginArray();
            for (SourceDecl source : sources) {
                w.beginObject();
                w.name("sourceId").value(source.sourceId);
                w.name("label").value(source.label);
                w.name("fetch").beginObject();
                w.name("type").value(source.fetch.type);
                w.name("url").value(source.fetch.url);
                w.name("domains").beginArray();
                for (String domain : source.fetch.domains) {
                    w.value(domain);
                }
                w.endArray();
                w.name("intervalMinutes").value(source.fetch.intervalMinutes);
                if (source.fetch.wifiOnly) {
                    w.name("wifiOnly").value(true);
                }
                w.name("maxBytes").value(source.fetch.maxBytes);
                w.endObject();
                w.name("idPolicy").beginObject().name("stableId").value(source.idPolicy.stableId).endObject();
                w.endObject();
            }
            w.endArray();
        }
        if (events != null) {
            w.name("events").beginObject();
            if (events.subscribe != null && !events.subscribe.isEmpty()) {
                w.name("subscribe").beginArray();
                for (String type : events.subscribe) {
                    w.value(type);
                }
                w.endArray();
            }
            if (events.emit != null && !events.emit.isEmpty()) {
                w.name("emit").beginArray();
                for (String type : events.emit) {
                    w.value(type);
                }
                w.endArray();
            }
            w.endObject();
        }
        if (ai != null) {
            w.name("ai").beginObject();
            w.name("purposes").beginArray();
            for (String purpose : ai.purposes) {
                w.value(purpose);
            }
            w.endArray();
            w.name("dailyQuota").value(ai.dailyQuota);
            w.endObject();
        }
        if (schedule != null && !schedule.isEmpty()) {
            w.name("schedule").beginArray();
            for (ScheduleTask task : schedule) {
                w.beginObject();
                w.name("taskId").value(task.taskId);
                w.name("periodMinutes").value(task.periodMinutes);
                if (task.wifiOnly) {
                    w.name("wifiOnly").value(true);
                }
                if (task.charging) {
                    w.name("charging").value(true);
                }
                w.endObject();
            }
            w.endArray();
        }
        if (ui != null) {
            w.name("ui").beginObject();
            if (ui.badges != null) {
                w.name("badges").value(ui.badges.booleanValue());
            }
            if (ui.detailSections != null) {
                w.name("detailSections").beginArray();
                for (DetailSection section : ui.detailSections) {
                    w.beginObject();
                    w.name("id").value(section.id);
                    w.name("title").value(section.title);
                    w.name("type").value(section.type);
                    w.endObject();
                }
                w.endArray();
            }
            if (ui.settingsSchema != null) {
                w.name("settingsSchema").beginArray();
                for (SettingField field : ui.settingsSchema) {
                    w.beginObject();
                    w.name("key").value(field.key);
                    w.name("type").value(field.type);
                    if (field.min != null) {
                        w.name("min").value(field.min.longValue());
                    }
                    if (field.max != null) {
                        w.name("max").value(field.max.longValue());
                    }
                    if (field.defaultValue instanceof Boolean) {
                        w.name("default").value(((Boolean) field.defaultValue).booleanValue());
                    } else if (field.defaultValue instanceof Long) {
                        w.name("default").value(((Long) field.defaultValue).longValue());
                    } else if (field.defaultValue instanceof String) {
                        w.name("default").value((String) field.defaultValue);
                    } else if (field.defaultValue != null) {
                        throw new IllegalStateException("manifest: unsupported default value type");
                    }
                    if (field.options != null) {
                        w.name("options").beginArray();
                        for (String option : field.options) {
                            w.value(option);
                        }
                        w.endArray();
                    }
                    w.endObject();
                }
                w.endArray();
            }
            if (ui.pages != null && !ui.pages.isEmpty()) {
                w.name("pages").beginArray();
                for (PageDecl page : ui.pages) {
                    w.beginObject();
                    w.name("id").value(page.id);
                    w.name("title").value(page.title);
                    w.name("entry").value(page.entry);
                    w.endObject();
                }
                w.endArray();
            }
            w.endObject();
        }
        if (hooks != null) {
            w.name("hooks").beginObject();
            if (hooks.onLoad != null) {
                w.name("onLoad").value(hooks.onLoad);
            }
            if (hooks.onEvent != null) {
                w.name("onEvent").value(hooks.onEvent);
            }
            if (hooks.onTask != null) {
                w.name("onTask").value(hooks.onTask);
            }
            if (hooks.onUnload != null) {
                w.name("onUnload").value(hooks.onUnload);
            }
            w.endObject();
        }
        w.endObject();
        return w.toString();
    }

    /** Required for source and logic plugins: bridge surface the plugin is built against. */
    public static final class Api {
        public final int minApiVersion;

        public Api(int minApiVersion) {
            this.minApiVersion = minApiVersion;
        }
    }

    public static final class Author {
        public final String name;
        public final String fingerprint;
        public final String url;

        public Author(String name, String fingerprint, String url) {
            this.name = name;
            this.fingerprint = fingerprint;
            this.url = url;
        }
    }

    public static final class SourceDecl {
        public final String sourceId;
        public final String label;
        public final FetchDecl fetch;
        public final IdPolicyDecl idPolicy;

        public SourceDecl(String sourceId, String label, FetchDecl fetch, IdPolicyDecl idPolicy) {
            this.sourceId = sourceId;
            this.label = label;
            this.fetch = fetch;
            this.idPolicy = idPolicy;
        }
    }

    public static final class FetchDecl {
        public final String type;
        public final String url;
        public final List<String> domains;
        public final int intervalMinutes;
        public final boolean wifiOnly;
        public final int maxBytes;

        public FetchDecl(String type, String url, List<String> domains, int intervalMinutes,
                boolean wifiOnly, int maxBytes) {
            this.type = type;
            this.url = url;
            this.domains = domains;
            this.intervalMinutes = intervalMinutes;
            this.wifiOnly = wifiOnly;
            this.maxBytes = maxBytes;
        }
    }

    public static final class IdPolicyDecl {
        public final String stableId;

        public IdPolicyDecl(String stableId) {
            this.stableId = stableId;
        }
    }

    public static final class EventsDecl {
        public final List<String> subscribe;
        public final List<String> emit;

        public EventsDecl(List<String> subscribe, List<String> emit) {
            this.subscribe = subscribe;
            this.emit = emit;
        }
    }

    public static final class AiDecl {
        public final List<String> purposes;
        public final int dailyQuota;

        public AiDecl(List<String> purposes, int dailyQuota) {
            this.purposes = purposes;
            this.dailyQuota = dailyQuota;
        }
    }

    public static final class ScheduleTask {
        public final String taskId;
        public final int periodMinutes;
        public final boolean wifiOnly;
        public final boolean charging;

        public ScheduleTask(String taskId, int periodMinutes, boolean wifiOnly, boolean charging) {
            this.taskId = taskId;
            this.periodMinutes = periodMinutes;
            this.wifiOnly = wifiOnly;
            this.charging = charging;
        }
    }

    public static final class UiDecl {
        public final Boolean badges;
        public final List<DetailSection> detailSections;
        public final List<SettingField> settingsSchema;
        public final List<PageDecl> pages;

        public UiDecl(Boolean badges, List<DetailSection> detailSections,
                List<SettingField> settingsSchema, List<PageDecl> pages) {
            this.badges = badges;
            this.detailSections = detailSections;
            this.settingsSchema = settingsSchema;
            this.pages = pages;
        }
    }

    /** One plugin-owned HTML page surfaced inside the app (ui.pages, BCPP/Manifest v1). */
    public static final class PageDecl {
        public final String id;
        public final String title;
        public final String entry;

        public PageDecl(String id, String title, String entry) {
            this.id = id;
            this.title = title;
            this.entry = entry;
        }
    }

    public static final class DetailSection {
        public final String id;
        public final String title;
        public final String type;

        public DetailSection(String id, String title, String type) {
            this.id = id;
            this.title = title;
            this.type = type;
        }
    }

    public static final class SettingField {
        public final String key;
        public final String type;
        public final Long min;
        public final Long max;
        public final Object defaultValue;
        public final List<String> options;

        public SettingField(String key, String type, Long min, Long max, Object defaultValue,
                List<String> options) {
            this.key = key;
            this.type = type;
            this.min = min;
            this.max = max;
            this.defaultValue = defaultValue;
            this.options = options;
        }
    }

    /**
     * Lifecycle hooks a logic plugin implements (BCPP/Manifest v1, decision D-14).
     *
     * <p>Each value names the global JS/Lua function the host calls: {@code true} in the manifest
     * means "the default name" ({@code onLoad}, {@code onEvent}, ...) and a string names a custom
     * function. {@code null} means the hook is not implemented. The parser normalizes both manifest
     * spellings into these function names, so this class always holds call targets.
     */
    public static final class Hooks {
        public final String onLoad;
        public final String onEvent;
        public final String onTask;
        public final String onUnload;

        public Hooks(String onLoad, String onEvent, String onTask, String onUnload) {
            this.onLoad = onLoad;
            this.onEvent = onEvent;
            this.onTask = onTask;
            this.onUnload = onUnload;
        }
    }

    /** Never-mutating helper: permissions as wire strings (for logs and index documents). */
    public List<String> permissionWires() {
        List<String> wires = new ArrayList<String>(permissions.size());
        for (PluginPermission permission : permissions) {
            wires.add(permission.wire());
        }
        return wires;
    }
}
