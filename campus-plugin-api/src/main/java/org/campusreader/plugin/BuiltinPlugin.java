package org.campusreader.plugin;

import java.util.List;

/**
 * A JVM-resident plugin (BCPP L2 runtime "builtin"). Loaded by the host's plugin manager,
 * driven on a single-threaded executor, and expected to hand back control quickly.
 * Third-party plugins do not ship in this form (decision D-05): builtins are platform-owned.
 */
public interface BuiltinPlugin {
    String id();

    /** Platform event types this plugin wants; must be covered by its manifest permissions. */
    List<String> eventSubscriptions();

    void onEvent(PluginContext context, EventEnvelope event);

    default void onLoad(PluginContext context) {
    }

    default void onUnload() {
    }
}
