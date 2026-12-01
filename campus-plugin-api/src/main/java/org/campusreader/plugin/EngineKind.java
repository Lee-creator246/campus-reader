package org.campusreader.plugin;

/** Plugin execution engine. R1 validates both; only {@code declarative} sources and JVM builtins run. */
public enum EngineKind {
    DECLARATIVE("declarative"),
    QUICKJS("quickjs");

    private final String wire;

    EngineKind(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    public static EngineKind fromWire(String value) {
        for (EngineKind kind : values()) {
            if (kind.wire.equals(value)) {
                return kind;
            }
        }
        return null;
    }
}
