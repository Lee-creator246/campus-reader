package org.campusreader.plugin.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class JsRuntimeTest {

    private class RecordingBridge : JsBridge {
        val calls = mutableListOf<Pair<String, String>>()
        var reject: String? = null
        private var error = "{\"code\":\"UNAVAILABLE\",\"message\":\"rejected\"}"

        override fun call(op: String, argsJson: String): String? {
            calls.add(op to argsJson)
            val rejection = reject
            if (rejection != null && op == rejection) {
                error = "{\"code\":\"POLICY_DENIED\",\"message\":\"not allowed\"}"
                return null
            }
            return when (op) {
                "notices.get" -> "{\"source\":\"rss:abc\",\"stableId\":\"n1\",\"revision\":7}"
                else -> "{}"
            }
        }

        override fun lastError(): String = error
    }

    @Test
    fun evaluatesScriptAndBridgesCalls() {
        val bridge = RecordingBridge()
        JsRuntime.create(16L * 1024 * 1024, 256 * 1024, 5_000).use { runtime ->
            runtime.start(bridge)
            runtime.loadScript(
                """
                function onEvent(ctx, event) {
                  var item = JSON.parse(bcpp.call("notices.get", JSON.stringify({source: "rss:abc", stableId: "n1"})));
                  console.log("seen", item.revision);
                  return JSON.stringify({ok: true, revision: item.revision});
                }
                """.trimIndent(),
                "main.js"
            )
            val result = runtime.invokeHook("onEvent", "[{\"pluginId\":\"x\"},{\"type\":\"notice.new\"}]")
            assertEquals("{\"ok\":true,\"revision\":7}", result)
            assertTrue(bridge.calls.any { it.first == "notices.get" })
            assertTrue(bridge.calls.any { it.first == "log.write" })
        }
    }

    @Test
    fun bridgeRejectionBecomesJsError() {
        val bridge = RecordingBridge().apply { reject = "notices.get" }
        JsRuntime.create(16L * 1024 * 1024, 256 * 1024, 5_000).use { runtime ->
            runtime.start(bridge)
            runtime.loadScript(
                """
                function onEvent(ctx, event) {
                  try { bcpp.call("notices.get", "{}"); return "{\"caught\":false}"; }
                  catch (e) { return JSON.stringify({caught: true, message: e.message}); }
                }
                """.trimIndent(),
                "main.js"
            )
            val result = runtime.invokeHook("onEvent", "[{},{}]")
            assertTrue(result!!.contains("\"caught\":true"))
            assertTrue(result.contains("POLICY_DENIED"))
        }
    }

    @Test
    fun missingHookReturnsNull() {
        JsRuntime.create(16L * 1024 * 1024, 256 * 1024, 5_000).use { runtime ->
            runtime.start(RecordingBridge())
            runtime.loadScript("function onLoad(ctx) { return \"{}\"; }", "main.js")
            assertNull(runtime.invokeHook("onEvent", "[{},{}]"))
            assertEquals("{}", runtime.invokeHook("onLoad", "[{}]"))
        }
    }

    @Test
    fun timeoutStopsInfiniteLoop() {
        JsRuntime.create(16L * 1024 * 1024, 256 * 1024, 300).use { runtime ->
            runtime.start(RecordingBridge())
            runtime.loadScript("function onEvent(ctx, event) { while (true) {} }", "main.js")
            var failed = false
            try {
                runtime.invokeHook("onEvent", "[{},{}]")
            } catch (e: JsRuntimeException) {
                failed = true
            }
            assertTrue("timeout must abort evaluation", failed)
        }
    }

    @Test
    fun interruptFromOtherThreadStopsScript() {
        JsRuntime.create(64L * 1024 * 1024, 256 * 1024, 30_000).use { runtime ->
            runtime.start(RecordingBridge())
            runtime.loadScript("function onEvent(ctx, event) { var i = 0; while (true) { i = i + 1; } }", "main.js")
            val started = CountDownLatch(1)
            val error = arrayOfNulls<Throwable>(1)
            val worker = Thread {
                try {
                    started.countDown()
                    runtime.invokeHook("onEvent", "[{},{}]")
                } catch (t: Throwable) {
                    error[0] = t
                }
            }
            worker.start()
            started.await(2, TimeUnit.SECONDS)
            Thread.sleep(300)
            runtime.interrupt()
            worker.join(5_000)
            assertTrue("worker must terminate", !worker.isAlive)
            assertTrue("interrupt must raise", error[0] is JsRuntimeException)
        }
    }

    @Test
    fun sandboxHasNoHostGlobals() {
        JsRuntime.create(16L * 1024 * 1024, 256 * 1024, 5_000).use { runtime ->
            runtime.start(RecordingBridge())
            runtime.loadScript(
                """
                function onEvent(ctx, event) {
                  var probe = {
                    fetch: typeof fetch,
                    require: typeof require,
                    process: typeof process,
                    xmlhttp: typeof XMLHttpRequest
                  };
                  return JSON.stringify(probe);
                }
                """.trimIndent(),
                "main.js"
            )
            val result = runtime.invokeHook("onEvent", "[{},{}]")!!
            assertTrue(result.contains("\"fetch\":\"undefined\""))
            assertTrue(result.contains("\"require\":\"undefined\""))
            assertTrue(result.contains("\"process\":\"undefined\""))
        }
    }
}
