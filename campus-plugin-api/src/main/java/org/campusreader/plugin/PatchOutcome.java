package org.campusreader.plugin;

/**
 * Outcome of submitting a derived result to a slot (BCPP section 3.4): first content under a
 * key is ACCEPTED; the same key with different content REPLACES the slot atomically; the same
 * key with identical content is DUPLICATE and stores nothing new.
 */
public enum PatchOutcome {
    ACCEPTED,
    REPLACED,
    DUPLICATE
}
