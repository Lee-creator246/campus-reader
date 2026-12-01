package org.campusreader.plugin.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

/**
 * Cross-implementation check: packages produced by the Node CLI in dev-ecosystem must verify with the
 * on-device Java verifier. This is the "developer tool chain → app installer" seam without a device.
 *
 * <p>The samples live outside the repository, so the test is skipped unless the directory exists.
 * Point {@code -Dbcpp.sample.dir=...} at another directory to run it elsewhere.
 */
@RunWith(RobolectricTestRunner.class)
public class PluginPackageInteropTest {

    private static final File SAMPLE_DIR =
            new File(System.getProperty("bcpp.sample.dir", "D:/DSH_school/dev-ecosystem/dist"));

    @Before
    public void requireSamples() {
        assumeTrue("sample plugin directory missing: " + SAMPLE_DIR, SAMPLE_DIR.isDirectory());
    }

    @Test
    public void worldNewsPackageVerifiesWithToolChainSignature() throws Exception {
        File file = new File(SAMPLE_DIR, "world-news-1.0.0.bplugin");
        assumeTrue(file.isFile());

        assertEquals("c9ce43b83f7f2ee97efd8511ab81dd86bf0c232356f15dba3ffe5c71d62d3bd0",
                PluginPackage.sha256HexOfFile(file));

        PluginPackage pkg = PluginPackage.read(RuntimeEnvironment.getApplication(), file);
        assertEquals("world-news", pkg.id);
        assertEquals("1.0.0", pkg.version);
        assertTrue(pkg.signed);
        assertEquals("46dd4ba00017becb7f5a0d53ab6bcf5c1250357b66e2f7076f827f5c70bc453d",
                pkg.publisherFingerprint);
        assertEquals(pkg.manifest.author.fingerprint, pkg.publisherFingerprint);
        // contentDigest reported by the CLI (signature message) must match the Java digest.
        assertEquals("9e17b36431ee91a38e459bc60bce4b272f06532a5b93c313f82b1b3ca45089b2", pkg.digest);
        assertNull(pkg.mainJs);
        assertFalse(pkg.manifest.sources.isEmpty());
        assertNotNull(pkg.manifest.sources.get(0).fetch);
        assertTrue(pkg.warnings.isEmpty());
    }

    @Test
    public void logicSamplesVerifyAndShipMainJs() throws Exception {
        String[] names = {
                "ai-summary-1.0.0.bplugin",
                "ai-filter-1.0.0.bplugin",
                "schedule-extract-1.0.0.bplugin",
        };
        for (String name : names) {
            File file = new File(SAMPLE_DIR, name);
            assumeTrue(file.isFile());
            PluginPackage pkg = PluginPackage.read(RuntimeEnvironment.getApplication(), file);
            assertTrue(name + " must be signed", pkg.signed);
            assertEquals(name, pkg.manifest.author.fingerprint, pkg.publisherFingerprint);
            assertNotNull(name + " must contain main.js", pkg.mainJs);
            assertFalse(name + " main.js must not be empty", pkg.mainJs.trim().isEmpty());
            assertTrue(name + " must declare logic hooks",
                    pkg.manifest.hooks != null && pkg.manifest.entry != null);
        }
    }

    @Test
    public void templatePackageVerifies() throws Exception {
        File file = new File(System.getProperty("bcpp.sample.dir",
                "D:/DSH_school/dev-ecosystem"), "template/dist/hello-bcpp-0.1.0.bplugin");
        assumeTrue(file.isFile());
        PluginPackage pkg = PluginPackage.read(RuntimeEnvironment.getApplication(), file);
        assertEquals("hello-bcpp", pkg.id);
        assertTrue(pkg.signed);
        assertNotNull(pkg.mainJs);
    }
}
