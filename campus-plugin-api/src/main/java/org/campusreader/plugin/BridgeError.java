package org.campusreader.plugin;

/** The eight bridge error codes (BCPP section 5); a value object, not an exception. */
public final class BridgeError {
    public enum Code {
        NOT_AUTHORIZED,
        QUOTA_EXCEEDED,
        BAD_ARGUMENT,
        TIMEOUT,
        UNAVAILABLE,
        POLICY_DENIED,
        /** Same key, same content: the platform kept the existing derived result. */
        DUPLICATE,
        /** The targeted notice revision moved; wait for notice.updated and re-derive. */
        STALE_TARGET
    }

    public final Code code;
    public final String message;

    public BridgeError(Code code, String message) {
        if (code == null) {
            throw new IllegalArgumentException("bridge error: code required");
        }
        this.code = code;
        this.message = message == null ? "" : message;
    }

    @Override
    public String toString() {
        return "BridgeError[" + code.name() + "]: " + message;
    }
}
