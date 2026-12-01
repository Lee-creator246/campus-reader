package org.campusreader.plugin;

/** Plugin manifest {@code kind}: what the plugin contributes. */
public enum PluginKind {
    SOURCE("source"),
    LOGIC("logic");

    private final String wire;

    PluginKind(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    public static PluginKind fromWire(String value) {
        for (PluginKind kind : values()) {
            if (kind.wire.equals(value)) {
                return kind;
            }
        }
        return null;
    }
}
