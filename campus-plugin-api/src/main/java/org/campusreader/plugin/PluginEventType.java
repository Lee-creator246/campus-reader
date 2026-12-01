package org.campusreader.plugin;

/** Platform event types plus the custom {@code plugin:<id>:<name>} namespace rule. */
public final class PluginEventType {
    public static final String NOTICE_NEW = "notice.new";
    public static final String NOTICE_UPDATED = "notice.updated";
    public static final String NOTICE_SUMMARY_READY = "notice.summary.ready";
    public static final String REFRESH_COMPLETED = "refresh.completed";
    public static final String NOTICE_OPENED = "notice.opened";

    private static final String[] PLATFORM = {NOTICE_NEW, NOTICE_UPDATED, NOTICE_SUMMARY_READY,
            REFRESH_COMPLETED, NOTICE_OPENED};

    private PluginEventType() {
    }

    public static boolean isPlatform(String type) {
        if (type == null) {
            return false;
        }
        for (String platform : PLATFORM) {
            if (platform.equals(type)) {
                return true;
            }
        }
        return false;
    }

    public static String[] platformTypes() {
        return PLATFORM.clone();
    }

    /** Custom types MUST be {@code plugin:<own pluginId>:<lowercase name>} (BCPP section 4). */
    public static boolean isValidCustom(String type, String pluginId) {
        if (type == null || pluginId == null) {
            return false;
        }
        String prefix = "plugin:" + pluginId + ":";
        if (!type.startsWith(prefix) || type.length() <= prefix.length()
                || type.length() > prefix.length() + 64) {
            return false;
        }
        return type.substring(prefix.length()).matches("[a-z0-9-]+");
    }
}
