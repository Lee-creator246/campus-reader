package org.campusreader.plugin.host;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.plugin.EventDedupeLedger;

/**
 * SQLite-backed execution idempotency ledger (BCPP §4, D-03). One claim per
 * (pluginId, dedupeKey); claims live for the platform retention window and are
 * purged opportunistically. Plugin failures release their claim so the event
 * can be redelivered (failure recovery).
 */
final class StoreEventDedupeLedger implements EventDedupeLedger {
    private final CampusNoticeStore store;

    StoreEventDedupeLedger(CampusNoticeStore store) { this.store = store; }

    @Override public boolean recordIfAbsent(String pluginId, String dedupeKey, long nowMs) {
        return store.recordDedupeClaim(pluginId, dedupeKey, nowMs);
    }

    @Override public void purge(long nowMs) { store.purgeDedupeClaims(nowMs); }

    /** Failure recovery: give the event back to the ledger so the next delivery can claim it. */
    void release(String pluginId, String dedupeKey) { store.releaseDedupeClaim(pluginId, dedupeKey); }
}
