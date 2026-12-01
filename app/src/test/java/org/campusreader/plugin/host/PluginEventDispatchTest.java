package org.campusreader.plugin.host;

import android.content.Context;

import org.campusreader.notices.CampusNoticeStore;
import org.campusreader.plugin.BuiltinPlugin;
import org.campusreader.plugin.EventEnvelope;
import org.campusreader.plugin.PluginContext;
import org.campusreader.plugin.PluginEventType;
import org.campusreader.plugin.PluginProducer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Dispatcher semantics (BCPP §4): ordered at-least-once delivery, ledger-backed dedupe,
 * failure recovery via claim release, and the 24h/3-failure circuit breaker.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PluginEventDispatchTest {

    static final class RecordingPlugin implements BuiltinPlugin {
        final String id;
        final List<String> subscriptions;
        final List<EventEnvelope> received = new ArrayList<EventEnvelope>();
        int invocations;
        int failFirst;

        RecordingPlugin(String id, List<String> subscriptions, int failFirst) {
            this.id = id;
            this.subscriptions = subscriptions;
            this.failFirst = failFirst;
        }

        @Override public String id() { return id; }

        @Override public List<String> eventSubscriptions() { return subscriptions; }

        @Override public void onEvent(PluginContext context, EventEnvelope event) {
            invocations++;
            if (failFirst >= invocations) throw new IllegalStateException("synthetic handler failure");
            received.add(event);
        }
    }

    static EventEnvelope envelope(String dedupeKey) {
        Map<String, Object> payload = new HashMap<String, Object>();
        payload.put("source", "rss:feed1");
        payload.put("stableId", "id:a1");
        payload.put("revision", 7L);
        payload.put("title", "示例通知");
        return EventEnvelope.builder()
                .eventId("event-" + dedupeKey)
                .type(PluginEventType.NOTICE_NEW)
                .occurredAtMs(1700000000000L)
                .producer(new PluginProducer(PluginProducer.PLATFORM_ID, "1.0.0"))
                .dedupeKey(dedupeKey)
                .payload(payload)
                .build();
    }

    @Test
    public void deliversEveryDistinctEventOnce() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            RecordingPlugin plugin = new RecordingPlugin("test-echo", Collections.singletonList(PluginEventType.NOTICE_NEW), 0);
            prefs.setEnabled("test-echo", true);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(plugin), prefs);

            dispatcher.dispatchNow(envelope("d1"));
            dispatcher.dispatchNow(envelope("d2"));

            assertEquals(2, plugin.invocations);
            assertEquals(2, plugin.received.size());
            assertEquals("d1", plugin.received.get(0).dedupeKey);
            assertEquals("d2", plugin.received.get(1).dedupeKey);
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }

    @Test
    public void duplicateDedupeKeyIsSkippedByLedger() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            RecordingPlugin plugin = new RecordingPlugin("test-echo", Collections.singletonList(PluginEventType.NOTICE_NEW), 0);
            prefs.setEnabled("test-echo", true);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(plugin), prefs);

            dispatcher.dispatchNow(envelope("dup"));
            dispatcher.dispatchNow(envelope("dup"));
            dispatcher.dispatchNow(envelope("dup"));

            assertEquals(1, plugin.invocations);
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }

    @Test
    public void disabledPluginIsNotInvokedAndLeavesNoClaim() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            RecordingPlugin plugin = new RecordingPlugin("test-off", Collections.singletonList(PluginEventType.NOTICE_NEW), 0);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(plugin), prefs);

            dispatcher.dispatchNow(envelope("off-1")); // default state: disabled
            assertEquals(0, plugin.invocations);

            prefs.setEnabled("test-off", true); // re-enable: the event arrives now, no claim was left behind
            dispatcher.dispatchNow(envelope("off-1"));
            assertEquals(1, plugin.invocations);
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }

    @Test
    public void handlerFailureReleasesClaimForRedelivery() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            RecordingPlugin plugin = new RecordingPlugin("test-flaky", Collections.singletonList(PluginEventType.NOTICE_NEW), 1);
            prefs.setEnabled("test-flaky", true);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(plugin), prefs);

            dispatcher.dispatchNow(envelope("flaky")); // first attempt fails -> claim released
            assertEquals(1, plugin.invocations);
            assertTrue("one failure is below the breaker limit", prefs.canReceive("test-flaky"));
            dispatcher.dispatchNow(envelope("flaky")); // redelivered because the claim was released
            assertEquals(2, plugin.invocations);
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }

    @Test
    public void breakerStopsDeliveryAfterThreeFailuresWithin24h() {
        DatabaseTestContext context = new DatabaseTestContext(RuntimeEnvironment.getApplication());
        CampusNoticeStore store = new CampusNoticeStore(context, "local");
        PluginDispatcher dispatcher = null;
        try {
            PluginPrefs prefs = new PluginPrefs(context, "local");
            RecordingPlugin plugin = new RecordingPlugin("test-breaker", Collections.singletonList(PluginEventType.NOTICE_NEW), 1000);
            prefs.setEnabled("test-breaker", true);
            dispatcher = new PluginDispatcher(store, Collections.<BuiltinPlugin>singletonList(plugin), prefs);

            long now = System.currentTimeMillis();
            prefs.recordFailure("test-breaker", now);
            prefs.recordFailure("test-breaker", now + 1);
            assertTrue(prefs.canReceive("test-breaker"));
            prefs.recordFailure("test-breaker", now + 2);
            assertFalse(prefs.canReceive("test-breaker"));

            dispatcher.dispatchNow(envelope("breaker"));
            assertEquals("breaker keeps the plugin from receiving anything", 0, plugin.invocations);

            prefs.setEnabled("test-breaker", true); // manual re-enable clears the breaker
            assertTrue(prefs.canReceive("test-breaker"));
        } finally {
            if (dispatcher != null) dispatcher.shutdown();
            store.close();
            context.dispose();
        }
    }
}
