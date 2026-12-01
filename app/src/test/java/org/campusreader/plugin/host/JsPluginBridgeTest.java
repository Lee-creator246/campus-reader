package org.campusreader.plugin.host;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.plugin.BuiltinPlugin;
import org.campusreader.plugin.PluginManifest;
import org.campusreader.plugin.PluginManifestParser;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.util.ArrayList;
import java.util.UUID;

/** Bridge permission matrix: every channel must refuse before touching platform data (BCPP §5). */
@RunWith(RobolectricTestRunner.class)
public class JsPluginBridgeTest {

    private static final String PROFILE = "local";

    private static final class Ctx {
        DatabaseTestContext context;
        CampusNoticeStore store;
        StoreNotices notices;
        PluginDispatcher dispatcher;
        PluginLogStore logs;

        Ctx(Context application) {
            context = new DatabaseTestContext(application);
            store = new CampusNoticeStore(context, PROFILE);
            notices = new StoreNotices(store);
            dispatcher = new PluginDispatcher(store, new ArrayList<BuiltinPlugin>(),
                    new PluginPrefs(context, PROFILE));
            logs = PluginLogStore.open(context);
        }

        void dispose() {
            dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }

    @Test
    public void noticesGetIsRefusedWithoutMetadataPermission() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, manifestJson("plugin-bridge-a", "[\"events.subscribe\"]", ""));
            assertNull(bridge.call("notices.get", "{\"source\":\"rss:a\",\"stableId\":\"b\"}"));
            assertTrue(bridge.lastError().contains("NOT_AUTHORIZED"));
        } finally {
            ctx.dispose();
        }
    }

    @Test
    public void storePutIsRefusedWithoutStoragePermission() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, manifestJson("plugin-bridge-b", "[\"events.subscribe\"]", ""));
            assertNull(bridge.call("store.set", "{\"key\":\"counter\",\"value\":\"1\"}"));
            assertTrue(bridge.lastError().contains("NOT_AUTHORIZED"));
        } finally {
            ctx.dispose();
        }
    }

    @Test
    public void storeRoundTripsWithStoragePermission() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, manifestJson("plugin-bridge-c", "[\"storage\"]", ""));
            assertNotNull(bridge.call("store.set", "{\"key\":\"counter\",\"value\":\"42\"}"));
            String read = bridge.call("store.get", "{\"key\":\"counter\"}");
            assertNotNull(read);
            assertTrue(read.contains("42"));
        } finally {
            ctx.dispose();
        }
    }

    @Test
    public void eventsEmitMustUseThePluginOwnNamespace() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, manifestJson("plugin-bridge-d", "[\"events.subscribe\"]", ""));
            assertNull(bridge.call("events.emit", "{\"type\":\"notice.new\",\"payload\":{}}"));
            assertTrue(bridge.lastError().contains("POLICY_DENIED"));
            assertNull(bridge.call("events.emit", "{\"type\":\"plugin:someone-else:done\",\"payload\":{}}"));
            assertTrue(bridge.lastError().contains("POLICY_DENIED"));
            String own = bridge.call("events.emit", "{\"type\":\"plugin:plugin-bridge-d:done\",\"payload\":{\"count\":1}}");
            assertNotNull(own);
            assertTrue(own.contains("eventId"));
        } finally {
            ctx.dispose();
        }
    }

    @Test
    public void fetchRequiresNetworkPermission() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, manifestJson("plugin-bridge-e", "[\"events.subscribe\"]", ""));
            assertNull(bridge.call("fetch.request", "{\"url\":\"https://example.org/feed.xml\"}"));
            assertTrue(bridge.lastError().contains("NOT_AUTHORIZED"));
        } finally {
            ctx.dispose();
        }
    }

    @Test
    public void fetchRefusesUndeclaredAndNonHttpsOrigins() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, sourceManifestJson("plugin-bridge-f",
                    "[\"network.fetch\",\"source.register\"]", "example.org"));
            assertNull(bridge.call("fetch.request", "{\"url\":\"https://other.example.net/feed.xml\"}"));
            assertTrue(bridge.lastError().contains("POLICY_DENIED"));
            assertNull(bridge.call("fetch.request", "{\"url\":\"http://example.org/feed.xml\"}"));
            assertTrue(bridge.lastError().contains("POLICY_DENIED") || bridge.lastError().contains("BAD_ARGUMENT"));
        } finally {
            ctx.dispose();
        }
    }

    @Test
    public void aiInvokeRequiresAiPermission() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, manifestJson("plugin-bridge-g", "[\"events.subscribe\"]", ""));
            String refused = bridge.call("ai.invoke", "{\"purpose\":\"SUMMARY\",\"instruction\":\"return json\","
                    + "\"exactText\":\"hello\"}");
            assertNotNull(refused);
            assertTrue(refused.contains("NOT_AUTHORIZED"));
        } finally {
            ctx.dispose();
        }
    }

    @Test
    public void unknownOperationIsRejected() {
        Ctx ctx = new Ctx(RuntimeEnvironment.getApplication());
        try {
            JsPluginBridge bridge = bridge(ctx, manifestJson("plugin-bridge-h", "[\"events.subscribe\"]", ""));
            assertNull(bridge.call("shell.exec", "{}"));
            assertTrue(bridge.lastError().contains("BAD_ARGUMENT"));
        } finally {
            ctx.dispose();
        }
    }

    private static JsPluginBridge bridge(Ctx ctx, String manifestJson) {
        PluginManifest manifest = PluginManifestParser.parse(manifestJson).manifest;
        File dir = new File(ctx.context.getFilesDir(), "plugin-bridge-test-" + UUID.randomUUID());
        dir.mkdirs();
        InstalledPlugin plugin = new InstalledPlugin(manifest.id, manifest.version, manifest, dir,
                "digest", InstalledPlugin.Trust.LOCAL, "test", null, true);
        StorePatchSink sink = new StorePatchSink(ctx.store, ctx.notices, plugin.id);
        StoreEventDedupeLedger ledger = new StoreEventDedupeLedger(ctx.store);
        PluginContextImpl context = new PluginContextImpl(plugin.id, ctx.store, ctx.notices, sink,
                ledger, ctx.dispatcher);
        AiGateway ai = new AiGateway(ctx.context, PROFILE, ctx.logs);
        return new JsPluginBridge(ctx.context, plugin, context, ctx.logs, ai);
    }

    private static String manifestJson(String id, String permissions, String extra) {
        return "{"
                + "\"format\":\"bcpp.plugin.manifest\",\"formatVersion\":1,"
                + "\"id\":\"" + id + "\",\"name\":\"Bridge test\",\"version\":\"1.0.0\","
                + "\"kind\":\"logic\",\"entry\":\"main.js\","
                + "\"api\":{\"minApiVersion\":1},\"minAppVersion\":\"0.9.1\","
                + "\"author\":{\"name\":\"tests\",\"fingerprint\":\"" + FINGERPRINT + "\"},"
                + "\"description\":\"bridge permission matrix\","
                + "\"permissions\":" + permissions + ","
                + (permissions.contains("events.subscribe")
                        ? "\"events\":{\"subscribe\":[\"notice.new\"]}," : "")
                + "\"hooks\":{\"onEvent\":true}"
                + (extra.isEmpty() ? "" : "," + extra)
                + "}";
    }

    private static String sourceManifestJson(String id, String permissions, String domain) {
        return "{"
                + "\"format\":\"bcpp.plugin.manifest\",\"formatVersion\":1,"
                + "\"id\":\"" + id + "\",\"name\":\"Bridge test\",\"version\":\"1.0.0\","
                + "\"kind\":\"source\","
                + "\"api\":{\"minApiVersion\":1},\"minAppVersion\":\"0.9.1\","
                + "\"author\":{\"name\":\"tests\",\"fingerprint\":\"" + FINGERPRINT + "\"},"
                + "\"description\":\"bridge permission matrix\","
                + "\"permissions\":" + permissions + ","
                + "\"sources\":[{\"sourceId\":\"feed-a\",\"label\":\"Feed A\","
                + "\"fetch\":{\"type\":\"rss\",\"url\":\"https://" + domain + "/feed.xml\","
                + "\"domains\":[\"" + domain + "\"],\"intervalMinutes\":30},"
                + "\"idPolicy\":{\"stableId\":\"rss-digest\"}}]"
                + "}";
    }

    private static final String FINGERPRINT =
            "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
}
