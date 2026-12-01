package org.campusreader.plugin.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.IOException;
import java.util.List;

/** Market index contract (bcpp.market.index): parsing, trust labels and revocation handling. */
@RunWith(RobolectricTestRunner.class)
public class MarketClientTest {

    private static String index(String plugins) {
        return "{\"format\":\"bcpp.market.index\",\"version\":1,\"plugins\":[" + plugins + "]}";
    }

    private static String entry(String id, String version, String extra) {
        return "{\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\"" + version + "\","
                + "\"downloadUrl\":\"https://example.org/" + id + "-" + version + ".bplugin\","
                + "\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\""
                + (extra.isEmpty() ? "" : "," + extra) + "}";
    }

    @Test
    public void parsesListingsAndKeepsTrustHonest() throws Exception {
        List<MarketClient.Entry> entries = MarketClient.parseIndex(index(
                entry("plugin-one", "1.0.0", "\"trust\":\"official\",\"category\":\"reader\"")
                        + "," + entry("plugin-two", "2.1.0", "\"trust\":\"community\"")
                        + "," + entry("plugin-three", "0.3.0", "\"trust\":\"unknown-value\"")));
        assertEquals(3, entries.size());
        assertEquals("plugin-one", entries.get(0).id);
        assertEquals("1.0.0", entries.get(0).version);
        assertEquals(InstalledPlugin.Trust.OFFICIAL.label, entries.get(0).trustLabel());
        assertEquals(InstalledPlugin.Trust.COMMUNITY.label, entries.get(1).trustLabel());
        assertEquals(InstalledPlugin.Trust.UNVERIFIED.label, entries.get(2).trustLabel());
        assertTrue(entries.get(0).installable());
    }

    @Test
    public void revokedListingIsVisibleButNotInstallable() throws Exception {
        List<MarketClient.Entry> entries = MarketClient.parseIndex(index(
                entry("plugin-gone", "1.0.0", "\"revoked\":true")));
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).revoked);
        assertFalse(entries.get(0).installable());
    }

    @Test
    public void authorObjectRendersAsName() throws Exception {
        List<MarketClient.Entry> entries = MarketClient.parseIndex(index(
                entry("plugin-auth", "1.0.0", "\"author\":{\"name\":\"CampusReader DevKit\",\"fingerprint\":\"46dd4ba0\"}")));
        assertEquals("CampusReader DevKit", entries.get(0).author);
        assertTrue(entries.get(0).installable());
    }

    @Test
    public void legacyDownloadKeyStillParses() throws Exception {
        List<MarketClient.Entry> entries = MarketClient.parseIndex(index(
                "{\"id\":\"legacy-p\",\"name\":\"legacy-p\",\"version\":\"1.0.0\",\"download\":\"https://example.org/legacy.bplugin\"}"));
        assertEquals("https://example.org/legacy.bplugin", entries.get(0).downloadUrl);
        assertTrue(entries.get(0).installable());
    }

    @Test
    public void listingWithoutDownloadIsNotInstallable() throws Exception {
        List<MarketClient.Entry> entries = MarketClient.parseIndex(index(
                "{\"id\":\"plugin-nodl\",\"name\":\"x\",\"version\":\"1.0.0\"}"));
        assertEquals(1, entries.size());
        assertFalse(entries.get(0).installable());
    }

    @Test
    public void rejectsForeignDocumentFormat() {
        try {
            MarketClient.parseIndex("{\"format\":\"other.index\",\"version\":1,\"plugins\":[]}");
            fail("expected rejection");
        } catch (IOException rejected) {
            assertTrue(rejected.getMessage().contains("格式"));
        }
    }

    @Test
    public void rejectsBrokenJson() {
        try {
            MarketClient.parseIndex("not-json");
            fail("expected rejection");
        } catch (IOException rejected) {
            assertTrue(rejected.getMessage().length() > 0);
        }
    }

    @Test
    public void ignoresEntriesThatAreNotObjects() throws Exception {
        List<MarketClient.Entry> entries = MarketClient.parseIndex(index("42,\"text\",null"));
        assertEquals(0, entries.size());
    }
}
