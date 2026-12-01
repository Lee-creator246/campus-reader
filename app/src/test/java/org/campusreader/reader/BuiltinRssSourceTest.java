package org.campusreader.reader;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;

/**
 * The declarative RSS source must produce manifests that pass the frozen BCPP parser, and
 * portal hosts must stay outside every generated source declaration (BCPP §8 red line).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class BuiltinRssSourceTest {

    @Test
    public void ordinaryHttpsFeedProducesAValidManifest() {
        assertEquals("ok", BuiltinRssSource.validateManifest("https://example.com/feed.xml", "Example")[0]);
    }

    @Test
    public void portalHostsAreRejected() {
        assertEquals("invalid", BuiltinRssSource.validateManifest("https://my.bupt.edu.cn/list.xml", "My BUPT")[0]);
        assertEquals("invalid", BuiltinRssSource.validateManifest("https://vpn.bupt.edu.cn/feed.xml", "VPN")[0]);
        assertEquals("invalid", BuiltinRssSource.validateManifest("https://auth.bupt.edu.cn/notice.xml", "Auth")[0]);
    }

    @Test
    public void plainHttpIsRejected() {
        assertEquals("invalid", BuiltinRssSource.validateManifest("http://news.example.com/rss.xml", "News")[0]);
    }
}
