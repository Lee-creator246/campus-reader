package org.campusreader.plugin;

/**
 * Idempotency keys separate two concerns (BCPP section 3.4, decision D-01):
 * execution idempotency lives in the event dedupe ledger, while the key below names a
 * derived-result slot. The key MUST NOT contain pluginVersion, timestamps, or randomness, so
 * re-derivation after an upgrade lands on the same slot and is atomically replaced.
 */
public final class IdempotencyKey {
    /** Derivation kinds; the wire form is lowercase. */
    public enum Operation {
        EXTRACT("extract"),
        SUMMARIZE("summarize"),
        CLASSIFY("classify"),
        TAG("tag"),
        SCHEDULE("schedule");

        private final String wire;

        Operation(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        public static Operation fromWire(String value) {
            for (Operation operation : values()) {
                if (operation.wire.equals(value)) {
                    return operation;
                }
            }
            return null;
        }
    }

    private IdempotencyKey() {
    }

    public static String build(String pluginId, Operation operation, String source, String stableId,
            long revision) {
        return build(pluginId, operation, source, stableId, revision, null);
    }

    /**
     * Builds {@code <pluginId>/<op>/<source>/<stableId>/rev<revision>[/d<8hex>]}. The optional
     * digest slot discriminates re-derivations whose input is not the notice revision itself
     * (at most four digest slots per key family, LRU-evicted by the host).
     */
    public static String build(String pluginId, Operation operation, String source, String stableId,
            long revision, String digestHex8) {
        if (!PluginContract.isValidPluginId(pluginId)) {
            throw new IllegalArgumentException("idempotency: bad pluginId (version must never be embedded)");
        }
        if (operation == null) {
            throw new IllegalArgumentException("idempotency: operation required");
        }
        if (source == null || source.isEmpty() || source.length() > 256 || source.indexOf('/') >= 0) {
            throw new IllegalArgumentException("idempotency: bad source segment");
        }
        if (stableId == null || stableId.isEmpty() || stableId.length() > 256 || stableId.indexOf('/') >= 0) {
            throw new IllegalArgumentException("idempotency: bad stableId segment");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("idempotency: revision must not be negative");
        }
        StringBuilder key = new StringBuilder();
        key.append(pluginId).append('/').append(operation.wire()).append('/').append(source)
                .append('/').append(stableId).append("/rev").append(revision);
        if (digestHex8 != null) {
            if (!digestHex8.matches("[0-9a-f]{8}")) {
                throw new IllegalArgumentException("idempotency: digest must be 8 lowercase hex digits");
            }
            key.append("/d").append(digestHex8);
        }
        return key.toString();
    }

    /** Structural validation; keys containing a pluginVersion-like extra segment fail. */
    public static boolean isValid(String key) {
        return key != null && key.matches(PluginContract.IDEMPOTENCY_KEY);
    }
}
