package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginManifestParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Installed plugin tree. Layout: {@code files/plugins/<id>/current} holds the active version
 * string; each version lives in {@code files/plugins/<id>/<version>/}. Trust and catalog metadata
 * are stored in {@code files/plugins/<id>/meta.json} so the list stays truthful after restarts.
 */
public final class PluginRegistry {
    static final String CURRENT = "current";
    static final String PREVIOUS = "previous";
    static final String META = "meta.json";

    private PluginRegistry() { }

    public static File root(Context context) {
        File dir = new File(context.getApplicationContext().getFilesDir(), "plugins");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File pluginDir(Context context, String pluginId) {
        return new File(root(context), pluginId);
    }

    /** All installed plugin versions, sorted by id. Broken directories are skipped, never fatal. */
    public static List<InstalledPlugin> installed(Context context) {
        List<InstalledPlugin> out = new ArrayList<InstalledPlugin>();
        File[] children = root(context).listFiles();
        if (children == null) return out;
        for (File child : children) {
            if (!child.isDirectory()) continue;
            String id = child.getName();
            InstalledPlugin plugin = load(context, id);
            if (plugin != null) out.add(plugin);
        }
        Collections.sort(out, new Comparator<InstalledPlugin>() {
            @Override public int compare(InstalledPlugin left, InstalledPlugin right) {
                return left.id.compareTo(right.id);
            }
        });
        return out;
    }

    public static InstalledPlugin find(Context context, String pluginId) {
        if (pluginId == null || pluginId.isEmpty()) return null;
        return load(context, pluginId);
    }

    public static boolean isInstalled(Context context, String pluginId) {
        return find(context, pluginId) != null;
    }

    public static String currentVersion(Context context, String pluginId) {
        File dir = pluginDir(context, pluginId);
        return readText(new File(dir, CURRENT));
    }

    public static String previousVersion(Context context, String pluginId) {
        File dir = pluginDir(context, pluginId);
        return readText(new File(dir, PREVIOUS));
    }

    public static List<String> versions(Context context, String pluginId) {
        List<String> out = new ArrayList<String>();
        File[] children = pluginDir(context, pluginId).listFiles();
        if (children == null) return out;
        for (File child : children) {
            if (child.isDirectory()) out.add(child.getName());
        }
        Collections.sort(out);
        return out;
    }

    static InstalledPlugin load(Context context, String pluginId) {
        File dir = pluginDir(context, pluginId);
        if (!dir.isDirectory()) return null;
        String version = readText(new File(dir, CURRENT));
        if (version.isEmpty()) version = newestVersion(context, pluginId);
        if (version.isEmpty()) return null;
        File versionDir = new File(dir, version);
        File manifestFile = new File(versionDir, PluginPackage.ENTRY_MANIFEST);
        if (!manifestFile.isFile()) return null;
        String manifestJson = readText(manifestFile);
        PluginManifest manifest;
        try {
            manifest = PluginManifestParser.parse(manifestJson).manifest;
        } catch (IllegalArgumentException broken) {
            return null; // A broken manifest hides the plugin from the list; files stay untouched.
        }
        String meta = readText(new File(dir, META));
        InstalledPlugin.Trust trust = InstalledPlugin.Trust.UNVERIFIED;
        String sourceLabel = "";
        String digest = "";
        try {
            org.json.JSONObject json = new org.json.JSONObject(meta);
            trust = trustOf(json.optString("trust"));
            sourceLabel = json.optString("source", "");
            digest = json.optString("digest", "");
        } catch (Exception ignored) { /* meta is advisory */ }
        boolean engineAvailable = new File(versionDir, PluginPackage.ENTRY_MAIN).isFile();
        return new InstalledPlugin(manifest.id, version, manifest, versionDir, digest, trust, sourceLabel,
                readText(new File(dir, PREVIOUS)), engineAvailable);
    }

    private static String newestVersion(Context context, String pluginId) {
        List<String> versions = versions(context, pluginId);
        String newest = "";
        for (String candidate : versions) {
            if (newest.isEmpty() || compareSemver(candidate, newest) > 0) newest = candidate;
        }
        return newest;
    }

    public static int compareSemver(String left, String right) {
        int[] a = numeric(left);
        int[] b = numeric(right);
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            if (a[i] != b[i]) return a[i] < b[i] ? -1 : 1;
        }
        return 0;
    }

    private static int[] numeric(String version) {
        String core = version;
        int dash = core.indexOf('-');
        if (dash >= 0) core = core.substring(0, dash);
        String[] parts = core.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try { out[i] = Integer.parseInt(parts[i]); } catch (NumberFormatException ignored) { out[i] = 0; }
        }
        return out;
    }

    static InstalledPlugin.Trust trustOf(String value) {
        for (InstalledPlugin.Trust trust : InstalledPlugin.Trust.values()) {
            if (trust.name().equalsIgnoreCase(value)) return trust;
        }
        return InstalledPlugin.Trust.UNVERIFIED;
    }

    static String readText(File file) {
        if (file == null || !file.isFile()) return "";
        try {
            InputStream in = new FileInputStream(file);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int read;
                while ((read = in.read(buffer)) >= 0) out.write(buffer, 0, read);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } catch (IOException unreadable) {
            return "";
        }
    }

    static void writeText(File file, String value) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("mkdirs");
        java.io.FileOutputStream out = new java.io.FileOutputStream(file, false);
        try {
            out.write(value.getBytes(StandardCharsets.UTF_8));
        } finally {
            out.close();
        }
    }
}
