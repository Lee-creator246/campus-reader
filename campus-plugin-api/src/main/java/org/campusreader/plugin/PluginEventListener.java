package org.campusreader.plugin;

/**
 * A plugin's event handler (BCPP Lifecycle hooks.onEvent). Must be idempotent per
 * dedupeKey, return promptly (cooperative cancellation applies), and never block.
 */
public interface PluginEventListener {
    void onEvent(PluginContext context, EventEnvelope event);
}
