package org.campusreader.plugin.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Install / upgrade / rollback / uninstall lifecycle against the real on-disk registry. */
@RunWith(RobolectricTestRunner.class)
public class PluginInstallerTest {

    private static final String PROFILE = "local";
    private static final String FINGERPRINT =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test
    public void installsPluginIntoTheRegistry() throws Exception {
        Context context = application();
        String id = "plugin-" + suffix();
        PluginInstaller.Result result = PluginInstaller.install(context, packageFor(id, "1.0.0"),
                InstalledPlugin.Trust.LOCAL, "本地导入");
        assertNotNull(result.plugin);
        assertFalse(result.upgraded);
        assertEquals(id, result.plugin.id);
        assertEquals("1.0.0", result.plugin.version);
        assertEquals(InstalledPlugin.Trust.LOCAL, result.plugin.trust);
        InstalledPlugin found = PluginRegistry.find(context, id);
        assertNotNull(found);
        assertTrue(new File(found.dir, "main.js").isFile());
    }

    @Test
    public void upgradeKeepsPreviousVersionForRollback() throws Exception {
        Context context = application();
        String id = "plugin-" + suffix();
        PluginInstaller.install(context, packageFor(id, "1.0.0"), InstalledPlugin.Trust.LOCAL, "本地导入");
        PluginInstaller.Result upgraded = PluginInstaller.install(context, packageFor(id, "1.1.0"),
                InstalledPlugin.Trust.LOCAL, "本地导入");
        assertTrue(upgraded.upgraded);
        assertEquals("1.0.0", upgraded.previousVersion);
        assertEquals("1.1.0", PluginRegistry.currentVersion(context, id));
        assertEquals("1.0.0", PluginRegistry.previousVersion(context, id));
        assertTrue(PluginRegistry.versions(context, id).contains("1.0.0"));
    }

    @Test
    public void rollbackRestoresPreviousVersion() throws Exception {
        Context context = application();
        String id = "plugin-" + suffix();
        PluginInstaller.install(context, packageFor(id, "1.0.0"), InstalledPlugin.Trust.LOCAL, "本地导入");
        PluginInstaller.install(context, packageFor(id, "1.1.0"), InstalledPlugin.Trust.LOCAL, "本地导入");
        assertTrue(PluginInstaller.rollback(context, id));
        assertEquals("1.0.0", PluginRegistry.currentVersion(context, id));
        assertEquals("1.1.0", PluginRegistry.previousVersion(context, id));
    }

    @Test
    public void uninstallRemovesFilesAndPluginStateButKeepsDerivedResults() throws Exception {
        DatabaseTestContext context = new DatabaseTestContext(application());
        CampusNoticeStore store = new CampusNoticeStore(context, PROFILE);
        try {
            String id = "plugin-" + suffix();
            PluginInstaller.install(context, packageFor(id, "1.0.0"), InstalledPlugin.Trust.LOCAL, "本地导入");
            store.putPluginState(id, "counter", "7", System.currentTimeMillis());
            assertEquals("7", store.pluginState(id, "counter"));
            PluginInstaller.uninstall(context, id, store);
            assertNull(PluginRegistry.find(context, id));
            assertFalse(PluginRegistry.pluginDir(context, id).exists());
            assertNull(store.pluginState(id, "counter"));
        } finally {
            store.close();
            context.dispose();
        }
    }

    @Test
    public void exportProducesReinstallablePackageWithoutSignature() throws Exception {
        Context context = application();
        String id = "plugin-" + suffix();
        InstalledPlugin installed = PluginInstaller.install(context, packageFor(id, "1.0.0"),
                InstalledPlugin.Trust.LOCAL, "本地导入").plugin;
        File exported = new File(context.getCacheDir(), "export-" + id + ".bplugin");
        PluginInstaller.export(context, installed, exported);
        PluginPackage pkg = PluginPackage.read(context, exported);
        assertEquals(id, pkg.id);
        assertEquals("1.0.0", pkg.version);
        assertFalse(pkg.signed);
        assertNotNull(pkg.mainJs);
    }

    private static Context application() {
        return RuntimeEnvironment.getApplication();
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static File packageFor(String id, String version) throws Exception {
        Context context = application();
        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        entries.put(PluginPackage.ENTRY_MANIFEST, manifest(id, version).getBytes(StandardCharsets.UTF_8));
        entries.put("main.js", ("function onEvent(ctx, event) { return 'ok'; }").getBytes(StandardCharsets.UTF_8));
        File file = new File(context.getCacheDir(), id + "-" + version + ".bplugin");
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

    private static String manifest(String id, String version) {
        return "{"
                + "\"format\":\"bcpp.plugin.manifest\",\"formatVersion\":1,"
                + "\"id\":\"" + id + "\",\"name\":\"Lifecycle plugin\",\"version\":\"" + version + "\","
                + "\"kind\":\"logic\",\"entry\":\"main.js\","
                + "\"api\":{\"minApiVersion\":1},\"minAppVersion\":\"0.9.1\","
                + "\"author\":{\"name\":\"tests\",\"fingerprint\":\"" + FINGERPRINT + "\"},"
                + "\"description\":\"installer lifecycle test\","
                + "\"permissions\":[\"events.subscribe\"],"
                + "\"events\":{\"subscribe\":[\"notice.new\"]},"
                + "\"hooks\":{\"onEvent\":true}"
                + "}";
    }
}
