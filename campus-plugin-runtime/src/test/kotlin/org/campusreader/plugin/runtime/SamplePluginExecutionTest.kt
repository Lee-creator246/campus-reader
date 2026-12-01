package org.campusreader.plugin.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * Runs the real sample plugins (built by the Node tool chain) inside the real QuickJS engine.
 *
 * Only `main.js` is executed: the JS bridge is a stub that records calls, so this checks the
 * JS↔host ABI (bcpp.call shapes) end to end without Android. Packages live outside the repository,
 * so the test is skipped when the sample directory is absent; override with `-Dbcpp.sample.dir=...`.
 */
class SamplePluginExecutionTest {

    private val sampleDir = File(System.getProperty("bcpp.sample.dir", "D:/DSH_school/dev-ecosystem/dist"))

    private val bodyText =
        "关于2026年寒假放假安排的通知\n各位同学:\n2026年寒假自1月12日开始,2月20日结束," +
            "请同学们合理安排返家乡行程,并于2月21日前返校报到。"

    /** Minimal JSON string escaper (no org.json in this module's unit test classpath). */
    private fun esc(value: String): String {
        val out = StringBuilder(value.length + 16)
        for (ch in value) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch < ' ') out.append(String.format("\\u%04x", ch.code)) else out.append(ch)
            }
        }
        return out.toString()
    }

    private fun quote(value: String): String = "\"" + esc(value) + "\""

    private fun packageScript(name: String): String? {
        val file = File(sampleDir, name)
        if (!file.isFile) return null
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("main.js") ?: return null
            val out = ByteArrayOutputStream()
            zip.getInputStream(entry).use { it.copyTo(out) }
            return out.toByteArray().toString(Charsets.UTF_8)
        }
    }

    private fun itemJson(stableId: String = "n-2026-01"): String =
        "{\"schemaVersion\":1,\"source\":\"rss:examples\",\"stableId\":\"$stableId\",\"revision\":7," +
            "\"title\":\"关于2026年寒假放假安排的通知\",\"publishedMs\":1763000000000," +
            "\"excerpt\":${quote(bodyText.take(60))},\"bodyText\":${quote(bodyText)}," +
            "\"flags\":{\"isRead\":false,\"isLater\":false,\"hasBody\":true}," +
            "\"provenance\":{\"fetchedBy\":\"platform:test\",\"channel\":\"sqlite\"}}"

    private inner class StubBridge : JsBridge {
        val calls = mutableListOf<Pair<String, String>>()
        override fun call(op: String, argsJson: String): String? {
            calls += op to argsJson
            return when (op) {
                "log.write" -> "{}"
                "store.get" -> "null"
                "store.set", "store.delete" -> "{\"ok\":true}"
                "store.keys" -> "{\"keys\":[]}"
                "notices.get" -> itemJson()
                "notices.list" -> "{\"items\":[${itemJson()}],\"nextCursor\":null}"
                "ai.invoke" -> "{\"ok\":true,\"json\":{\"summary\":\"2026年寒假自1月12日至2月20日,2月21日前返校报到。\"," +
                    "\"evidence\":\"2026年寒假自1月12日开始\",\"deadline\":null,\"location\":null}," +
                    "\"usage\":{\"remainingToday\":-1}}"
                "patch.submit" -> "{\"status\":\"ACCEPTED\",\"appliedAtMs\":1763000001000}"
                "fetch.request" -> "{\"status\":200,\"headers\":{},\"bodyText\":\"<rss/>\",\"truncated\":false}"
                "schedule.query" -> "{\"taskId\":\"t\",\"lastRunAtMs\":null,\"nextRunAtMs\":null,\"running\":false}"
                "ui.register" -> "{\"ok\":true}"
                else -> null
            }
        }

        override fun lastError(): String = "{\"code\":\"BAD_ARGUMENT\",\"message\":\"unsupported op\"}"
    }

    private fun runSample(name: String, pluginId: String, type: String): Pair<String, StubBridge> {
        val script = packageScript(name)
        assumeTrue("sample package missing: $name", script != null)
        val bridge = StubBridge()
        val runtime = JsRuntime.create(32L * 1024 * 1024, 512L * 1024, 5_000L)
        try {
            runtime.start(bridge)
            runtime.loadScript(script!!, "main.js")
            val ctx = "{\"pluginId\":\"$pluginId\",\"pluginVersion\":\"1.0.0\",\"apiVersion\":1,\"profile\":\"local\"}"
            val event = "{\"eventId\":\"e1\",\"type\":\"$type\",\"occurredAtMs\":1763000000000," +
                "\"expiresAtMs\":0,\"producer\":{\"pluginId\":\"platform\",\"pluginVersion\":\"1.0.0\"}," +
                "\"dedupeKey\":\"notice.new:rss:examples:n-2026-01\",\"payload\":{\"items\":[${itemJson()}]}}"
            val args = "[${quote(ctx)},${quote(event)}]"
            return (runtime.invokeHook("onEvent", args) ?: "") to bridge
        } finally {
            runtime.close()
        }
    }

    @Test
    fun aiSummarySampleCallsAiAndSubmitsPatch() {
        val (result, bridge) = runSample("ai-summary-1.0.0.bplugin", "ai-summary", "notice.new")
        val ops = bridge.calls.map { it.first }
        assertTrue("expected ai.invoke in $ops", ops.contains("ai.invoke"))
        assertTrue("expected patch.submit in $ops", ops.contains("patch.submit"))
        assertTrue("expected notices.get in $ops", ops.contains("notices.get"))
        assertTrue("expected store.set ledger write in $ops", ops.contains("store.set"))
        assertTrue("result=$result", result.contains("\"accepted\":1"))

        val patchJson = bridge.calls.first { it.first == "patch.submit" }.second
        assertTrue("patch=$patchJson",
            patchJson.contains("\"idempotencyKey\":\"ai-summary/summarize/rss:examples/n-2026-01/rev7\""))
        assertTrue("evidence quote must come from the notice text: $patchJson",
            patchJson.contains(quote("2026年寒假自1月12日开始")))
        assertTrue("patch must carry five required parts: $patchJson",
            patchJson.contains("\"target\"") && patchJson.contains("\"producer\"") &&
                patchJson.contains("\"generatedAtMs\"") && patchJson.contains("\"evidence\"") &&
                patchJson.contains("\"patch\""))
        val aiArgs = bridge.calls.first { it.first == "ai.invoke" }.second
        assertEquals(true, aiArgs.contains("\"purpose\":\"SUMMARY\""))
        assertTrue(aiArgs.contains("关于2026年寒假放假安排的通知"))
    }

    @Test
    fun aiSummarySampleSkipsDuplicateViaLedger() {
        val script = packageScript("ai-summary-1.0.0.bplugin")
        assumeTrue(script != null)
        val ops = mutableListOf<String>()
        val bridge = object : JsBridge {
            override fun call(op: String, argsJson: String): String? {
                ops += op
                return when (op) {
                    "store.get" -> "\"done\""
                    "notices.get" -> itemJson()
                    "log.write", "store.set" -> "{}"
                    "ai.invoke" -> "{\"ok\":true,\"json\":{\"summary\":\"s\",\"evidence\":\"e\"}}"
                    "patch.submit" -> "{\"status\":\"ACCEPTED\"}"
                    else -> null
                }
            }

            override fun lastError(): String = "{}"
        }
        val runtime = JsRuntime.create(32L * 1024 * 1024, 512L * 1024, 5_000L)
        try {
            runtime.start(bridge)
            runtime.loadScript(script!!, "main.js")
            val ctx = "{\"pluginId\":\"ai-summary\",\"pluginVersion\":\"1.0.0\",\"apiVersion\":1}"
            val event = "{\"type\":\"notice.new\",\"payload\":{\"items\":[${itemJson()}]}}"
            val result = runtime.invokeHook("onEvent", "[${quote(ctx)},${quote(event)}]") ?: ""
            assertTrue("result=$result", result.contains("\"accepted\":0"))
            assertTrue("duplicate must not call AI: $ops", !ops.contains("ai.invoke"))
            assertTrue("duplicate must not submit patch: $ops", !ops.contains("patch.submit"))
        } finally {
            runtime.close()
        }
    }

    @Test
    fun aiSummarySampleIgnoresOtherEventTypes() {
        val (result, bridge) = runSample("ai-summary-1.0.0.bplugin", "ai-summary", "notice.opened")
        assertTrue("result=$result", result.contains("\"ignored\":true"))
        assertTrue("no bridge calls expected: ${bridge.calls}", bridge.calls.isEmpty())
    }

    @Test
    fun aiFilterSampleStaysLocal() {
        val (result, bridge) = runSample("ai-filter-1.0.0.bplugin", "ai-filter", "notice.new")
        val ops = bridge.calls.map { it.first }
        assertTrue("ai-filter must stay local (no ai.invoke): $ops", !ops.contains("ai.invoke"))
        assertTrue("result=$result", result.contains("ok"))
    }

    @Test
    fun scheduleExtractSampleProposesSchedule() {
        val (result, bridge) = runSample("schedule-extract-1.0.0.bplugin", "schedule-extract", "notice.new")
        val ops = bridge.calls.map { it.first }
        assertTrue("expected ai.invoke in $ops", ops.contains("ai.invoke"))
        val patches = bridge.calls.filter { it.first == "patch.submit" }
        assertTrue("schedule plugin must submit at most one patch: $ops", patches.size <= 1)
        if (patches.isNotEmpty()) {
            val patch = patches.first().second
            assertTrue("scheduleProposal must stay a suggestion: $patch",
                patch.contains("\"scheduleProposal\"") || patch.contains("\"summary\"") ||
                    patch.contains("\"importanceHint\""))
        }
        assertTrue("result=$result", result.contains("ok"))
    }
}
