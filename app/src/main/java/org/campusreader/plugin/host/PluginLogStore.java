package org.campusreader.plugin.host;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Bounded per-plugin run log. Plain text, app-private, capped at {@link #MAX_BYTES}; the oldest
 * lines are dropped so a chatty plugin cannot fill local storage. Logs never leave the device
 * and never contain credentials (the bridge refuses payloads that do).
 */
public final class PluginLogStore {
    static final long MAX_BYTES = 64L * 1024;
    static final int MAX_TAIL_LINES = 200;

    private final File dir;

    private PluginLogStore(File dir) { this.dir = dir; }

    public static PluginLogStore open(Context context) {
        File dir = new File(context.getApplicationContext().getFilesDir(), "plugin-logs");
        if (!dir.exists()) dir.mkdirs();
        return new PluginLogStore(dir);
    }

    private File fileFor(String pluginId) {
        String safe = pluginId.replaceAll("[^a-z0-9._-]", "_");
        return new File(dir, safe + ".log");
    }

    /** Appends one timestamped line, trimming the file back to the byte budget. */
    public void append(String pluginId, String level, String message) {
        String line = stamp() + " " + (level == null ? "info" : level) + " " + sanitize(message) + "\n";
        File file = fileFor(pluginId);
        try {
            long existing = file.length();
            if (existing + line.length() > MAX_BYTES) {
                List<String> keptLines = tail(pluginId, MAX_TAIL_LINES / 2);
                StringBuilder builder = new StringBuilder();
                for (String kept : keptLines) builder.append(kept).append('\n');
                byte[] keptBytes = builder.toString().getBytes(StandardCharsets.UTF_8);
                int start = Math.max(0, keptBytes.length - (int) (MAX_BYTES / 2));
                FileOutputStream out = new FileOutputStream(file, false);
                try {
                    out.write(keptBytes, start, keptBytes.length - start);
                } finally {
                    out.close();
                }
            }
            FileOutputStream out = new FileOutputStream(file, true);
            try {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
        } catch (IOException ignored) {
            // Logging must never break plugin execution.
        }
    }

    /** Last lines of the plugin log, oldest first. */
    public List<String> tail(String pluginId, int maxLines) {
        File file = fileFor(pluginId);
        List<String> result = new ArrayList<String>();
        if (!file.exists()) return result;
        try {
            FileInputStream in = new FileInputStream(file);
            try {
                long length = file.length();
                long budget = Math.min(length, MAX_BYTES);
                in.skip(length - budget);
                byte[] bytes = new byte[(int) budget];
                int read = 0;
                while (read < bytes.length) {
                    int step = in.read(bytes, read, bytes.length - read);
                    if (step <= 0) break;
                    read += step;
                }
                String[] lines = new String(bytes, 0, read, StandardCharsets.UTF_8).split("\n");
                int skip = Math.max(0, lines.length - Math.max(1, maxLines));
                for (int i = skip; i < lines.length; i++) {
                    if (lines[i].isEmpty()) continue;
                    result.add(lines[i]);
                }
                return result;
            } finally {
                in.close();
            }
        } catch (IOException unreadable) {
            return result;
        }
    }

    public void clear(String pluginId) {
        File file = fileFor(pluginId);
        if (file.exists()) file.delete();
    }

    void deleteAll(String pluginId) { clear(pluginId); }

    private static String stamp() {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(new Date());
    }

    private static String sanitize(String message) {
        if (message == null) return "";
        String flat = message.replace('\n', ' ').replace('\r', ' ');
        return flat.length() > 300 ? flat.substring(0, 300) : flat;
    }
}
