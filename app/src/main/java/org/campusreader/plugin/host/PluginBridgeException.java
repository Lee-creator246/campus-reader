package org.campusreader.plugin.host;

import org.campusreader.plugin.BridgeError;

/**
 * Runtime carrier for a bridge rejection. Builtin plugins receive this when the host refuses
 * a patch submission (STALE_TARGET / POLICY_DENIED / UNAVAILABLE); the failure is reported to
 * the dispatcher, which releases the dedupe claim so the event can be retried later.
 */
public final class PluginBridgeException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final BridgeError error;

    public PluginBridgeException(BridgeError error) {
        super(error.code.name() + (error.message == null ? "" : (": " + error.message)));
        this.error = error;
    }

    public BridgeError error() { return error; }
}
