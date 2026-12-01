package org.campusreader.plugin.host;

import android.content.Context;

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.campusreader.plugin.PluginKind;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginManifestParser;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Validated {@code .bplugin} container (BCPP package spec). A package is a ZIP whose entries are
 * limited to safe names and bounded sizes; {@code manifest.json} is parsed with the same strict
 * manifest parser the platform uses for every plugin, and an optional {@code signature.json}
 * carries an Ed25519 signature over a deterministic content digest.
 *
 * <p>Signature semantics are deliberately modest: a valid signature proves that whoever produced
 * the package holds the private key matching {@code manifest.author.fingerprint}. It is not a
 * platform endorsement; the SHA-256 shown in the store is an integrity check, not developer
 * identity.
 */
public final class PluginPackage {
    public static final String ENTRY_MANIFEST = "manifest.json";
    public static final String ENTRY_MAIN = "main.js";
    public static final String ENTRY_SIGNATURE = "signature.json";
    public static final long MAX_ZIP_BYTES = 4L * 1024 * 1024;
    public static final long MAX_UNCOMPRESSED_BYTES = 16L * 1024 * 1024;
    public static final long MAX_ENTRY_BYTES = 8L * 1024 * 1024;
    public static final int MAX_ENTRIES = 256;
    private static final long MAX_MANIFEST_BYTES = 16384;
    private static final long MAX_RATIO = 200;
    private static final Pattern ENTRY_NAME = Pattern.compile("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*");
    private static final Pattern HEX64 = Pattern.compile("[a-f0-9]{64}");
    private static final Pattern HEX128 = Pattern.compile("[a-f0-9]{128}");

    public final String id;
    public final String version;
    public final PluginManifest manifest;
    public final String manifestJson;
    public final String mainJs;
    public final List<String> warnings;
    public final String digest;
    public final boolean signed;
    public final String publisherFingerprint;
    public final List<String> assetNames;
    public final long uncompressedBytes;

    private final File file;

    private PluginPackage(File file, PluginManifest manifest, String manifestJson, String mainJs,
                          List<String> warnings, String digest, boolean signed, String fingerprint,
                          List<String> assetNames, long uncompressedBytes) {
        this.file = file;
        this.manifest = manifest;
        this.id = manifest.id;
        this.version = manifest.version;
        this.manifestJson = manifestJson;
        this.mainJs = mainJs;
        this.warnings = warnings;
        this.digest = digest;
        this.signed = signed;
        this.publisherFingerprint = fingerprint;
        this.assetNames = assetNames;
        this.uncompressedBytes = uncompressedBytes;
    }

    public File file() { return file; }

    /** Package rejection with a stable code suitable for user-facing explanations. */
    public static final class Rejected extends Exception {
        private static final long serialVersionUID = 1L;
        public final String code;

        public Rejected(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** Reads and fully validates a package file without touching the installed plugin tree. */
    public static PluginPackage read(Context context, File file) throws Rejected {
        if (file == null || !file.isFile()) throw new Rejected("MISSING", "安装包不存在");
        if (file.length() > MAX_ZIP_BYTES) throw new Rejected("TOO_LARGE", "安装包超过 4 MiB 上限");
        ZipFile zip = null;
        try {
            zip = new ZipFile(file);
            Map<String, byte[]> contents = readEntries(zip);
            byte[] manifestBytes = contents.get(ENTRY_MANIFEST);
            if (manifestBytes == null) throw new Rejected("MISSING_MANIFEST", "安装包缺少 manifest.json");
            if (manifestBytes.length > MAX_MANIFEST_BYTES) throw new Rejected("MANIFEST_TOO_LARGE", "manifest 超过 16 KiB");
            String manifestJson = new String(manifestBytes, StandardCharsets.UTF_8);
            PluginManifestParser.Result parsed;
            try {
                parsed = PluginManifestParser.parse(manifestJson);
            } catch (IllegalArgumentException invalid) {
                throw new Rejected("BAD_MANIFEST", "manifest 校验失败：" + invalid.getMessage());
            }
            PluginManifest manifest = parsed.manifest;
            // Every declared page (ui.pages) must ship in the container; the page host cannot fall
            // back to anything when the entry is missing, so reject the whole package.
            List<PluginManifest.PageDecl> pages = manifest.ui == null ? null : manifest.ui.pages;
            if (pages != null) {
                for (PluginManifest.PageDecl page : pages) {
                    if (page == null || page.entry == null || !contents.containsKey(page.entry)) {
                        String entry = page == null || page.entry == null ? "" : page.entry;
                        throw new Rejected("MISSING_PAGE", "插件页面资源缺失：" + entry);
                    }
                }
            }
            String mainJs = null;
            byte[] mainBytes = contents.get(ENTRY_MAIN);
            if (manifest.kind == PluginKind.LOGIC) {
                if (mainBytes == null) throw new Rejected("MISSING_MAIN", "逻辑插件缺少 main.js");
                mainJs = new String(mainBytes, StandardCharsets.UTF_8);
            }
            String digest = digestOf(contents);
            List<String> assets = new ArrayList<String>();
            for (String name : contents.keySet()) {
                if (name.startsWith("assets/")) assets.add(name);
            }
            Collections.sort(assets);
            boolean signed = false;
            String fingerprint = null;
            byte[] signatureBytes = contents.get(ENTRY_SIGNATURE);
            if (signatureBytes != null) {
                Signed signedInfo = verifySignature(signatureBytes, digest);
                if (!signedInfo.fingerprint.equals(manifest.author.fingerprint)) {
                    throw new Rejected("SIGNATURE_MISMATCH", "签名公钥与 manifest 开发者指纹不一致");
                }
                signed = true;
                fingerprint = signedInfo.fingerprint;
            }
            long total = 0;
            for (byte[] value : contents.values()) total += value.length;
            return new PluginPackage(file, manifest, manifestJson, mainJs, parsed.warnings, digest, signed,
                    fingerprint, assets, total);
        } catch (IOException unreadable) {
            throw new Rejected("UNREADABLE", "安装包无法读取（可能已损坏）");
        } finally {
            if (zip != null) {
                try { zip.close(); } catch (IOException ignored) { /* nothing to release */ }
            }
        }
    }

    /** Copies validated entries out of the package into {@code target} (install staging helper). */
    public void extractTo(File target, File file) throws Rejected {
        ZipFile zip = null;
        try {
            zip = new ZipFile(file);
            Map<String, byte[]> contents = readEntries(zip);
            if (!target.exists() && !target.mkdirs()) throw new Rejected("IO", "无法创建安装目录");
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                if (ENTRY_SIGNATURE.equals(entry.getKey())) continue;
                File destination = new File(target, entry.getKey());
                File parent = destination.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) throw new Rejected("IO", "无法创建安装目录");
                java.io.FileOutputStream out = new java.io.FileOutputStream(destination, false);
                try {
                    out.write(entry.getValue());
                } finally {
                    out.close();
                }
            }
        } catch (IOException unreadable) {
            throw new Rejected("IO", "安装文件写入失败");
        } finally {
            if (zip != null) {
                try { zip.close(); } catch (IOException ignored) { /* nothing to release */ }
            }
        }
    }

    private static Map<String, byte[]> readEntries(ZipFile zip) throws IOException, Rejected {
        Map<String, byte[]> contents = new HashMap<String, byte[]>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        int count = 0;
        long total = 0;
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory()) throw new Rejected("BAD_ENTRY", "安装包不允许目录条目");
            if (name.endsWith("/")) throw new Rejected("BAD_ENTRY", "安装包不允许目录条目");
            if (!ENTRY_NAME.matcher(name).matches() || name.contains("..")) {
                throw new Rejected("BAD_PATH", "安装包包含非法路径：" + name);
            }
            if (++count > MAX_ENTRIES) throw new Rejected("TOO_MANY_ENTRIES", "安装包条目超过 256 个上限");
            long size = entry.getSize();
            if (size < 0 || size > MAX_ENTRY_BYTES) throw new Rejected("ENTRY_TOO_LARGE", "单个文件超过 8 MiB 上限");
            long compressed = entry.getCompressedSize();
            if (compressed > 0 && size / Math.max(1, compressed) > MAX_RATIO) {
                throw new Rejected("SUSPICIOUS_RATIO", "安装包压缩比异常，已拒绝安装");
            }
            total += size;
            if (total > MAX_UNCOMPRESSED_BYTES) throw new Rejected("TOO_LARGE", "解压后超过 16 MiB 上限");
            InputStream in = zip.getInputStream(entry);
            try {
                byte[] bytes = readAll(in, MAX_ENTRY_BYTES);
                if (bytes.length != size) throw new Rejected("BAD_ENTRY", "安装包条目大小不一致");
                contents.put(name, bytes);
            } finally {
                in.close();
            }
        }
        if (count == 0) throw new Rejected("EMPTY", "安装包为空");
        return contents;
    }

    private static byte[] readAll(InputStream in, long limit) throws IOException, Rejected {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        long total = 0;
        while ((read = in.read(buffer)) >= 0) {
            total += read;
            if (total > limit) throw new Rejected("ENTRY_TOO_LARGE", "单个文件超过上限");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    /** Deterministic digest: sorted entry names, name + content hash, signature excluded. */
    static String digestOf(Map<String, byte[]> contents) throws Rejected {
        List<String> names = new ArrayList<String>(contents.keySet());
        Collections.sort(names);
        StringBuilder builder = new StringBuilder();
        for (String name : names) {
            if (ENTRY_SIGNATURE.equals(name)) continue;
            builder.append(name).append('\n').append(sha256Hex(contents.get(name))).append('\n');
        }
        return sha256Hex(builder.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static final class Signed {
        final String fingerprint;

        Signed(String fingerprint) { this.fingerprint = fingerprint; }
    }

    private static Signed verifySignature(byte[] signatureJson, String digest) throws Rejected {
        JSONObject json;
        try {
            json = new JSONObject(new String(signatureJson, StandardCharsets.UTF_8));
        } catch (Exception invalid) {
            throw new Rejected("BAD_SIGNATURE", "signature.json 不是合法 JSON");
        }
        if (!"ed25519".equals(json.optString("algorithm"))) {
            throw new Rejected("BAD_SIGNATURE", "仅支持 ed25519 签名");
        }
        String publicKey = json.optString("publicKey", "").toLowerCase(Locale.ROOT);
        String signature = json.optString("signature", "").toLowerCase(Locale.ROOT);
        if (!HEX64.matcher(publicKey).matches()) throw new Rejected("BAD_SIGNATURE", "公钥格式不正确");
        if (!HEX128.matcher(signature).matches()) throw new Rejected("BAD_SIGNATURE", "签名格式不正确");
        try {
            Ed25519Signer signer = new Ed25519Signer();
            signer.init(false, new Ed25519PublicKeyParameters(hex(publicKey), 0));
            // The publisher signs the raw 32-byte digest (see PLUGIN_PACKAGE_SPEC.md §签名对象).
            byte[] message = hex(digest);
            signer.update(message, 0, message.length);
            if (!signer.verifySignature(hex(signature))) {
                throw new Rejected("BAD_SIGNATURE", "签名校验未通过，安装包可能被修改");
            }
        } catch (Rejected rejected) {
            throw rejected;
        } catch (RuntimeException invalid) {
            throw new Rejected("BAD_SIGNATURE", "签名校验失败");
        }
        return new Signed(sha256Hex(hex(publicKey)));
    }

    static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    static String sha256Hex(byte[] value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(value);
            StringBuilder builder = new StringBuilder(hashed.length * 2);
            for (byte b : hashed) builder.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return builder.toString();
        } catch (Exception unavailable) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    static String sha256HexOfFile(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception unavailable) {
            throw new IOException("SHA-256 unavailable");
        }
        FileInputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) digest.update(buffer, 0, read);
        } finally {
            in.close();
        }
        byte[] hashed = digest.digest();
        StringBuilder builder = new StringBuilder(hashed.length * 2);
        for (byte b : hashed) builder.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return builder.toString();
    }
}
