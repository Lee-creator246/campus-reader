package org.campusreader.plugin.host;

import org.campusreader.plugin.PluginManifest;

import java.io.File;
import java.io.IOException;

/** One installed plugin version as discovered on disk. Immutable value object. */
public final class InstalledPlugin {
    /** How the package reached this device; displayed verbatim so users are never misled. */
    public enum Trust {
        /** Shipped with the app (JVM builtin); never installed from a package. */
        BUILTIN("内置", "随应用提供，由平台维护"),
        /** Signature present and the publisher is in the signed official catalog. */
        OFFICIAL("官方验证", "签名有效，且在官方目录中登记"),
        /** Signature present and verified, publisher not in the official catalog. */
        COMMUNITY("社区签名", "签名有效；身份由开发者自证，平台未审核"),
        /** Imported from a local file by the user. */
        LOCAL("本地导入", "由你从本机文件导入，未经商店审核"),
        /** No usable signature. */
        UNVERIFIED("未验证", "没有可验证的签名，请自行判断来源");

        public final String label;
        public final String detail;

        Trust(String label, String detail) {
            this.label = label;
            this.detail = detail;
        }
    }

    public final String id;
    public final String version;
    public final PluginManifest manifest;
    public final File dir;
    public final String digest;
    public final Trust trust;
    public final String sourceLabel;
    public final String previousVersion;
    public final boolean engineAvailable;

    InstalledPlugin(String id, String version, PluginManifest manifest, File dir, String digest,
                    Trust trust, String sourceLabel, String previousVersion, boolean engineAvailable) {
        this.id = id;
        this.version = version;
        this.manifest = manifest;
        this.dir = dir;
        this.digest = digest;
        this.trust = trust == null ? Trust.UNVERIFIED : trust;
        this.sourceLabel = sourceLabel == null ? "" : sourceLabel;
        this.previousVersion = previousVersion;
        this.engineAvailable = engineAvailable;
    }

    public File mainScript() {
        return new File(dir, PluginPackage.ENTRY_MAIN);
    }

    public File manifestFile() {
        return new File(dir, PluginPackage.ENTRY_MANIFEST);
    }

    public boolean isJsPlugin() {
        return engineAvailable && mainScript().isFile();
    }

    /** Directory holding the packaged web assets ({@code ui.pages} entries live under it). */
    public File assetDir() {
        return new File(dir, "assets");
    }

    /**
     * Resolves one package-relative asset path (for example {@code assets/index.html}) inside the
     * installed version directory. Absolute paths and {@code ..} segments are refused, and the
     * canonical path must stay below {@link #dir}; {@code null} means "not a package asset".
     */
    public File assetFile(String relative) {
        if (relative == null) return null;
        String path = relative;
        if (path.isEmpty() || path.length() > 512) return null;
        if (path.charAt(0) == '/' || path.indexOf('\\') >= 0) return null;
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) return null;
        }
        try {
            File base = dir.getCanonicalFile();
            File candidate = new File(dir, path).getCanonicalFile();
            String basePath = base.getPath();
            String prefix = basePath.endsWith(File.separator) ? basePath : basePath + File.separator;
            return candidate.getPath().startsWith(prefix) ? candidate : null;
        } catch (IOException broken) {
            return null;
        }
    }
}
