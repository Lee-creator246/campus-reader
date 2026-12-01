package org.campusreader.plugin.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** .bplugin container contract: structure, limits, path safety and Ed25519 publisher binding. */
@RunWith(RobolectricTestRunner.class)
public class PluginPackageTest {

    private static final class KeyPair {
        final Ed25519PrivateKeyParameters privateKey = new Ed25519PrivateKeyParameters(new SecureRandom());
        final Ed25519PublicKeyParameters publicKey = privateKey.generatePublicKey();
        final String publicHex = hexOf(publicKey.getEncoded());
        final String fingerprint = PluginPackage.sha256Hex(publicKey.getEncoded());
    }

    @Test
    public void acceptsUnsignedPackageAndComputesStableDigest() throws Exception {
        Context context = application();
        File file = writePackage(contents(manifestJson("plugin-a", "1.0.0", fingerprintOf(new KeyPair())), "main.js", "console.log('hi');", null), null);
        PluginPackage pkg = PluginPackage.read(context, file);
        assertEquals("plugin-a", pkg.id);
        assertEquals("1.0.0", pkg.version);
        assertFalse(pkg.signed);
        String digest = pkg.digest;
        assertTrue(digest.matches("[a-f0-9]{64}"));
        PluginPackage again = PluginPackage.read(context, file);
        assertEquals(digest, again.digest);
    }

    @Test
    public void acceptsPackageSignedByTheDeclaredPublisher() throws Exception {
        Context context = application();
        KeyPair keys = new KeyPair();
        Map<String, byte[]> entries = contents(manifestJson("plugin-signed", "1.2.0", keys.fingerprint), "main.js", "1;", null);
        String digest = PluginPackage.digestOf(entries);
        entries.put(PluginPackage.ENTRY_SIGNATURE, signatureJson(keys, digest).getBytes(StandardCharsets.UTF_8));
        File file = writePackage(entries, null);
        PluginPackage pkg = PluginPackage.read(context, file);
        assertTrue(pkg.signed);
        assertEquals(keys.fingerprint, pkg.publisherFingerprint);
        assertEquals(digest, pkg.digest);
    }

    @Test
    public void rejectsPackageWhoseContentWasModifiedAfterSigning() throws Exception {
        Context context = application();
        KeyPair keys = new KeyPair();
        Map<String, byte[]> entries = contents(manifestJson("plugin-tampered", "1.0.0", keys.fingerprint), "main.js", "1;", null);
        String digest = PluginPackage.digestOf(entries);
        entries.put(PluginPackage.ENTRY_SIGNATURE, signatureJson(keys, digest).getBytes(StandardCharsets.UTF_8));
        entries.put("main.js", "evil();".getBytes(StandardCharsets.UTF_8));
        expectRejected(context, writePackage(entries, null), "BAD_SIGNATURE");
    }

    @Test
    public void rejectsSignatureFromAKeyOtherThanTheDeclaredFingerprint() throws Exception {
        Context context = application();
        KeyPair declared = new KeyPair();
        KeyPair signer = new KeyPair();
        Map<String, byte[]> entries = contents(manifestJson("plugin-imposter", "1.0.0", declared.fingerprint), "main.js", "1;", null);
        entries.put(PluginPackage.ENTRY_SIGNATURE, signatureJson(signer, PluginPackage.digestOf(entries)).getBytes(StandardCharsets.UTF_8));
        expectRejected(context, writePackage(entries, null), "SIGNATURE_MISMATCH");
    }

    @Test
    public void rejectsMissingManifest() throws Exception {
        Context context = application();
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put("main.js", "1;".getBytes(StandardCharsets.UTF_8));
        expectRejected(context, writePackage(entries, null), "MISSING_MANIFEST");
    }

    @Test
    public void rejectsPathTraversal() throws Exception {
        Context context = application();
        Map<String, byte[]> entries = contents(manifestJson("plugin-path", "1.0.0", fingerprintOf(new KeyPair())), "main.js", "1;", null);
        entries.put("../escape.js", "x".getBytes(StandardCharsets.UTF_8));
        expectRejected(context, writePackage(entries, null), "BAD_PATH");
    }

    @Test
    public void rejectsLogicPackageWithoutMainScript() throws Exception {
        Context context = application();
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put(PluginPackage.ENTRY_MANIFEST,
                manifestJson("plugin-nomain", "1.0.0", fingerprintOf(new KeyPair())).getBytes(StandardCharsets.UTF_8));
        expectRejected(context, writePackage(entries, null), "MISSING_MAIN");
    }

    @Test
    public void rejectsOversizedArchiveBeforeOpening() throws Exception {
        Context session = application();
        File big = new File(session.getCacheDir(), "big.bplugin");
        byte[] padding = new byte[(int) PluginPackage.MAX_ZIP_BYTES + 1024];
        FileOutputStream out = new FileOutputStream(big);
        try {
            out.write(padding);
        } finally {
            out.close();
        }
        expectRejected(session, big, "TOO_LARGE");
    }

    private static String fingerprintOf(KeyPair keys) {
        return keys.fingerprint;
    }

    private void expectRejected(Context context, File file, String code) {
        try {
            PluginPackage.read(context, file);
            fail("expected rejection " + code);
        } catch (PluginPackage.Rejected rejected) {
            assertEquals(code, rejected.code);
            assertNotNull(rejected.getMessage());
        } catch (Exception other) {
            fail("unexpected failure: " + other);
        }
    }

    private static Context application() {
        return RuntimeEnvironment.getApplication();
    }

    private static Map<String, byte[]> contents(String manifest, String name, String body, KeyPair unused) {
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put(PluginPackage.ENTRY_MANIFEST, manifest.getBytes(StandardCharsets.UTF_8));
        entries.put(name, body.getBytes(StandardCharsets.UTF_8));
        return entries;
    }

    private static String signatureJson(KeyPair keys, String digest) throws Exception {
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, keys.privateKey);
        byte[] message = hexBytes(digest);
        signer.update(message, 0, message.length);
        String signature = hexOf(signer.generateSignature());
        return "{\"algorithm\":\"ed25519\",\"publicKey\":\"" + keys.publicHex + "\",\"signature\":\"" + signature + "\"}";
    }

    private static String manifestJson(String id, String version, String fingerprint) {
        return "{"
                + "\"format\":\"bcpp.plugin.manifest\",\"formatVersion\":1,"
                + "\"id\":\"" + id + "\",\"name\":\"Test plugin\",\"version\":\"" + version + "\","
                + "\"kind\":\"logic\",\"entry\":\"main.js\","
                + "\"api\":{\"minApiVersion\":1},\"minAppVersion\":\"0.9.1\","
                + "\"author\":{\"name\":\"tests\",\"fingerprint\":\"" + fingerprint + "\"},"
                + "\"description\":\"package contract test\","
                + "\"permissions\":[\"events.subscribe\"],"
                + "\"events\":{\"subscribe\":[\"notice.new\"]},"
                + "\"hooks\":{\"onEvent\":true}"
                + "}";
    }

    private static File writePackage(Map<String, byte[]> entries, File target) throws Exception {
        Context context = application();
        File file = target != null ? target : new File(context.getCacheDir(),
                "pkg-" + System.nanoTime() + ".bplugin");
        ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file));
        try {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        } finally {
            zip.close();
        }
        return file;
    }

    private static byte[] hexBytes(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String hexOf(byte[] value) {
        StringBuilder builder = new StringBuilder(value.length * 2);
        for (byte b : value) {
            builder.append(Character.forDigit((b >> 4) & 0xf, 16));
            builder.append(Character.forDigit(b & 0xf, 16));
        }
        return builder.toString();
    }
}
