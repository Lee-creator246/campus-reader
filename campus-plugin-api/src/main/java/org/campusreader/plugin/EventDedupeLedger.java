package org.campusreader.plugin;

/**
 * Execution idempotency ledger (BCPP Events §4.2, decision D-03). recordIfAbsent returns
 * true exactly once per (pluginId, dedupeKey) within the retention window; purge drops
 * rows older than PluginContract.DEDUPE_RETENTION_MS and enforces the per-plugin FIFO cap.
 */
public interface EventDedupeLedger {
    boolean recordIfAbsent(String pluginId, String dedupeKey, long nowMs);

    void purge(long nowMs);
}
