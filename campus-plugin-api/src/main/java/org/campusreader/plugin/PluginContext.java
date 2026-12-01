package org.campusreader.plugin;

import java.util.List;

/**
 * The capability surface a running plugin sees (BCPP Bridge v1 logical operations).
 * Only nested channels are exposed; each enforces its own permission gate, quota, and
 * red lines. No credential, cookie, or portal-session object is reachable here.
 */
public interface PluginContext {
    String pluginId();

    Log log();

    Store store();

    Notices notices();

    Patch patch();

    Events events();

    /** log.write — no permission required; lines are truncated by the host. */
    interface Log {
        void write(String level, String message);
    }

    /** storage — per-plugin, per-account namespaced key/value; host adjudicates limits. */
    interface Store {
        String get(String key);

        void put(String key, String value);

        void remove(String key);

        /** Keys of this plugin's namespace starting with {@code prefix} (sorted by the host). */
        List<String> keys(String prefix);
    }

    /** notices.list / notices.get — read:metadata; body fields additionally need read:body. */
    interface Notices {
        List<InfoItem> list(InfoQuery query);

        InfoItem get(String source, String stableId);
    }

    /** patch.submit — notices.patch; returns the platform adjudication (D-01 semantics). */
    interface Patch {
        PatchOutcome submit(InfoPatch patch);
    }

    /** events.emit — own plugin:<id>:* domain only; platform events cannot be re-emitted. */
    interface Events {
        void emit(EventEnvelope envelope);
    }
}
