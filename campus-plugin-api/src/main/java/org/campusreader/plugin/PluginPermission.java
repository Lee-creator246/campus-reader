package org.campusreader.plugin;

import java.util.ArrayList;
import java.util.List;

/** The 14 BCPP v1 permission strings; unknown strings never parse. */
public enum PluginPermission {
    SOURCE_REGISTER("source.register"),
    NOTICES_READ_METADATA("notices.read:metadata"),
    NOTICES_READ_BODY("notices.read:body"),
    NOTICES_PATCH("notices.patch"),
    STORAGE("storage"),
    NETWORK_FETCH("network.fetch"),
    AI_INVOKE("ai.invoke"),
    EVENTS_SUBSCRIBE("events.subscribe"),
    SCHEDULE_CREATE("schedule.create"),
    NOTIFICATIONS_SUGGEST("notifications.suggest"),
    UI_BADGES("ui.badges"),
    UI_DETAIL_SECTIONS("ui.detailSections"),
    UI_PAGES("ui.pages"),
    UI_SETTINGS("ui.settings");

    private final String wire;

    PluginPermission(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    /** Returns null for unknown wires; callers decide whether that is an error. */
    public static PluginPermission fromWire(String value) {
        for (PluginPermission permission : values()) {
            if (permission.wire.equals(value)) {
                return permission;
            }
        }
        return null;
    }

    public static List<String> toWires(List<PluginPermission> permissions) {
        List<String> wires = new ArrayList<String>(permissions.size());
        for (PluginPermission permission : permissions) {
            wires.add(permission.wire);
        }
        return wires;
    }
}
