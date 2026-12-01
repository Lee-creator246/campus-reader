package org.campusreader.plugin;

/**
 * Compile-time constants and shared validation helpers for the BCPP v1 platform contract.
 * Values mirror BCPP_PROTOCOL.md (v0.1-draft) section 2/3/4/8; changes there MUST land here.
 */
public final class PluginContract {
    /** Bridge/API surface version negotiated between host and plugin manifests. */
    public static final int API_VERSION = 1;
    /** Data contract version carried by InfoItem/InfoPatch/InfoQuery documents. */
    public static final int DATA_SCHEMA_VERSION = 1;
    public static final int MANIFEST_FORMAT_VERSION = 1;
    public static final String MANIFEST_FORMAT = "bcpp.plugin.manifest";
    /** Accepted with a warning for migration; MUST be removed no earlier than BCPP v1.0. */
    public static final String MANIFEST_FORMAT_LEGACY = "campusreader-plugin";

    public static final int MAX_MANIFEST_BYTES = 16384;
    public static final int MAX_EVENT_PAYLOAD_BYTES = 32768;
    public static final int MAX_PLUGIN_EVENT_PAYLOAD_BYTES = 8192;
    public static final long EVENT_TTL_MS = 72L * 60L * 60L * 1000L;
    public static final long DEDUPE_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L;
    public static final int DEDUPE_MAX_ROWS_PER_PLUGIN = 500;
    public static final int MAX_EVIDENCE_ITEMS = 8;
    public static final int MAX_INFO_ITEM_TAGS = 32;

    /** Hosts owned by the portal login/VPN path; plugins must never reach them (D-07). */
    public static final String[] PORTAL_BLACKLIST_HOSTS =
            {"vpn.bupt.edu.cn", "my.bupt.edu.cn", "auth.bupt.edu.cn"};

    public static final String PLUGIN_ID = "^[a-z][a-z0-9-]{2,31}$";
    public static final String SEMVER = "^[0-9]+\\.[0-9]+\\.[0-9]+(-[0-9A-Za-z.-]+)?$";
    public static final String DOMAIN = "^[a-z0-9.-]+$";
    public static final String FINGERPRINT = "^[a-f0-9]{64}$";
    public static final String SOURCE_ID = "^[a-z][a-z0-9-]{1,31}$";
    public static final String TASK_ID = "^[a-z][a-z0-9-]{1,31}$";
    public static final String SETTING_KEY = "^[a-z][a-z0-9_]{0,31}$";
    public static final String IDEMPOTENCY_KEY =
            "^[a-z][a-z0-9-]{2,31}/(extract|summarize|classify|tag|schedule)/[^/]{1,256}/[^/]{1,256}"
                    + "/rev[0-9]{1,19}(/d[0-9a-f]{8})?$";

    private PluginContract() {
    }

    /** True when {@code host} equals a blacklisted portal host or is a subdomain of one. */
    public static boolean isBlacklistedHost(String host) {
        if (host == null) {
            return false;
        }
        for (String blocked : PORTAL_BLACKLIST_HOSTS) {
            if (host.equals(blocked) || host.endsWith("." + blocked)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isValidPluginId(String value) {
        return value != null && value.matches(PLUGIN_ID);
    }

    public static boolean isValidSemver(String value) {
        return value != null && value.matches(SEMVER);
    }

    private static boolean matches(String value, String pattern) {
        return value != null && value.matches(pattern);
    }

    /** Strict identity regexes shared with the manifest parser. */
    public static boolean isValidSourceId(String value) {
        return matches(value, SOURCE_ID);
    }

    public static boolean isValidTaskId(String value) {
        return matches(value, TASK_ID);
    }

    public static boolean isValidSettingKey(String value) {
        return matches(value, SETTING_KEY);
    }

    public static boolean isValidDomain(String value) {
        return matches(value, DOMAIN);
    }

    public static boolean isValidIdempotencyKey(String value) {
        return matches(value, IDEMPOTENCY_KEY);
    }

    /** Rejects https URLs with credentials, non-443 ports, or missing hosts. */
    public static boolean isValidHttpsUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > 2048) {
            return false;
        }
        java.net.URI uri;
        try {
            uri = new java.net.URI(value);
        } catch (java.net.URISyntaxException malformed) {
            return false;
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
            return false;
        }
        return uri.getPort() == -1 || uri.getPort() == 443;
    }
}
