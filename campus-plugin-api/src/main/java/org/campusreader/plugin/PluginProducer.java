package org.campusreader.plugin;

/** Who produced a derived result or event; audited but never part of idempotency keys. */
public final class PluginProducer {
    /** Reserved producer id for platform-originated events (outside the plugin id namespace). */
    public static final String PLATFORM_ID = "platform";

    public final String pluginId;
    public final String pluginVersion;

    public PluginProducer(String pluginId, String pluginVersion) {
        if (pluginId == null || pluginId.isEmpty() || pluginId.length() > 64 || pluginId.indexOf('/') >= 0) {
            throw new IllegalArgumentException("producer: bad pluginId");
        }
        if (pluginVersion == null || pluginVersion.isEmpty() || pluginVersion.length() > 64) {
            throw new IllegalArgumentException("producer: bad pluginVersion");
        }
        this.pluginId = pluginId;
        this.pluginVersion = pluginVersion;
    }

    public String toJson() {
        StrictJson.Writer w = new StrictJson.Writer();
        w.beginObject();
        w.name("pluginId").value(pluginId);
        w.name("pluginVersion").value(pluginVersion);
        w.endObject();
        return w.toString();
    }

    @SuppressWarnings("unchecked")
    public static PluginProducer fromJson(String text) {
        Object root = StrictJson.parse(text);
        if (!(root instanceof java.util.Map)) {
            throw new IllegalArgumentException("producer: root must be an object");
        }
        java.util.Map<String, Object> map = (java.util.Map<String, Object>) root;
        Object id = map.get("pluginId");
        Object version = map.get("pluginVersion");
        if (!(id instanceof String) || !(version instanceof String)) {
            throw new IllegalArgumentException("producer: pluginId and pluginVersion required");
        }
        return new PluginProducer((String) id, (String) version);
    }
}
