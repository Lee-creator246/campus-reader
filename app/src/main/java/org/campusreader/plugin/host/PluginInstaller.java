package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Install/uninstall/rollback for {@code .bplugin} packages. Installation is transactional:
 * the package is unpacked into a staging directory, validated again, then moved into
 * {@code plugins/<id>/<version>/} with a single rename. A failure never leaves a half-installed
 * plugin visible to the registry. The previous version is retained for one-step rollback.
 */
public final class PluginInstaller {
    private static final int KEEP_VERSIONS = 2;

    private PluginInstaller() { }

    public static final class Result {
        public final InstalledPlugin plugin;
        public final boolean upgraded;
        public final String previousVersion;

        Result(InstalledPlugin plugin, boolean upgraded, String previousVersion) {
            this.plugin = plugin;
            this.upgraded = upgraded;
            this.previousVersion = previousVersion;
        }
    }

    /** Installs one package; throws on validation failure and leaves the existing install intact. */
    public static Result install(Context context, File packageFile, InstalledPlugin.Trust trust,
                                 String sourceLabel) throws PluginPackage.Rejected, IOException {
        PluginPackage pkg = PluginPackage.read(context, packageFile);
        File staging = new File(new File(context.getApplicationContext().getFilesDir(), "plugin-staging"),
                "install-" + System.nanoTime());
        if (!staging.mkdirs()) throw new IOException("staging");
        boolean committed = false;
        try {
            pkg.extractTo(staging, packageFile);
            File pluginDir = PluginRegistry.pluginDir(context, pkg.id);
            if (!pluginDir.exists() && !pluginDir.mkdirs()) throw new IOException("plugin dir");
            String previous = PluginRegistry.currentVersion(context, pkg.id);
            File target = new File(pluginDir, pkg.version);
            if (target.exists()) deleteTree(target);
            if (!staging.renameTo(target)) throw new IOException("rename");
            committed = true;
            if (!previous.isEmpty() && !previous.equals(pkg.version)) {
                PluginRegistry.writeText(new File(pluginDir, PluginRegistry.PREVIOUS), previous);
            }
            PluginRegistry.writeText(new File(pluginDir, PluginRegistry.CURRENT), pkg.version);
            JSONObject meta = new JSONObject();
            try {
                meta.put("trust", trust.name());
                meta.put("source", sourceLabel == null ? "" : sourceLabel);
                meta.put("digest", pkg.digest);
                meta.put("signed", pkg.signed);
                meta.put("publisher", pkg.publisherFingerprint == null ? "" : pkg.publisherFingerprint);
                meta.put("installedAt", System.currentTimeMillis());
            } catch (org.json.JSONException broken) {
                throw new IOException("plugin metadata");
            }
            PluginRegistry.writeText(new File(pluginDir, PluginRegistry.META), meta.toString());
            pruneOldVersions(context, pkg.id, pkg.version);
            InstalledPlugin installed = PluginRegistry.find(context, pkg.id);
            if (installed == null) throw new IOException("registry");
            return new Result(installed, !previous.isEmpty() && !previous.equals(pkg.version), previous);
        } finally {
            if (!committed) deleteTree(staging);
            else deleteTree(staging);
        }
    }

    /** Removes plugin files and its saved state; derived results stay (D-06 orphan rule). */
    public static void uninstall(Context context, String pluginId, CampusNoticeStore store) throws IOException {
        File dir = PluginRegistry.pluginDir(context, pluginId);
        deleteTree(dir);
        if (store != null) store.clearPluginState(pluginId);
    }

    /** Restores the retained previous version, if any. */
    public static boolean rollback(Context context, String pluginId) throws IOException {
        File dir = PluginRegistry.pluginDir(context, pluginId);
        String previous = PluginRegistry.previousVersion(context, pluginId);
        if (previous.isEmpty()) return false;
        File target = new File(dir, previous);
        if (!target.isDirectory()) return false;
        String current = PluginRegistry.currentVersion(context, pluginId);
        PluginRegistry.writeText(new File(dir, PluginRegistry.CURRENT), previous);
        if (!current.isEmpty()) PluginRegistry.writeText(new File(dir, PluginRegistry.PREVIOUS), current);
        return true;
    }

    private static void pruneOldVersions(Context context, String pluginId, String keepVersion) {
        File dir = PluginRegistry.pluginDir(context, pluginId);
        File[] children = dir.listFiles();
        if (children == null) return;
        String previous = PluginRegistry.previousVersion(context, pluginId);
        List<File> removable = new ArrayList<File>();
        for (File child : children) {
            if (!child.isDirectory()) continue;
            String name = child.getName();
            if (name.equals(keepVersion) || name.equals(previous)) continue;
            removable.add(child);
        }
        for (File child : removable) deleteTree(child);
        List<String> versions = PluginRegistry.versions(context, pluginId);
        if (versions.size() > KEEP_VERSIONS) {
            String newest = keepVersion;
            for (String candidate : versions) {
                if (candidate.equals(keepVersion)) continue;
                if (!candidate.equals(previous)) deleteTree(new File(dir, candidate));
            }
        }
    }

    static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (!file.delete()) file.deleteOnExit();
    }

    /** Writes an unsigned copy of the installed version (drops signature.json and meta files). */
    public static void export(Context context, InstalledPlugin plugin, File target) throws IOException {
        java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(target));
        try {
            addToZip(zip, plugin.dir, plugin.dir, "");
        } finally {
            zip.close();
        }
    }

    private static void addToZip(java.util.zip.ZipOutputStream zip, File root, File dir, String prefix)
            throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children);
        for (File child : children) {
            String name = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            if (child.isDirectory()) {
                addToZip(zip, root, child, name);
                continue;
            }
            if (name.equals(PluginPackage.ENTRY_SIGNATURE) || name.equals("meta.json")) continue;
            zip.putNextEntry(new java.util.zip.ZipEntry(name));
            java.io.FileInputStream input = new java.io.FileInputStream(child);
            try {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) > 0) zip.write(buffer, 0, read);
            } finally {
                input.close();
            }
            zip.closeEntry();
        }
    }

    static String lastError() {
        return String.format(Locale.ROOT, "");
    }
}
