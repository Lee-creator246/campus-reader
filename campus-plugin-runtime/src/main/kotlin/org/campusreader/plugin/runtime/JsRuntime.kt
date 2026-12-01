package org.campusreader.plugin.runtime

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.QuickJsInterruptedException
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.define
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 宿主侧桥接接口:JS 侧 `bcpp.call(op, argsJson)` 最终落到这里。
 *
 * 实现方必须:
 * - 不向 JS 泄漏异常(失败时返回 null,并把错误写进 [lastError]),
 * - 自身完成权限、配额、超时检查,
 * - 在返回前完成全部阻塞工作(桥是同步的)。
 */
interface JsBridge {
    /** 返回结果 JSON 文本;返回 null 表示宿主拒绝(JS 侧抛 Error)。 */
    fun call(op: String, argsJson: String): String?

    /** 最近一次拒绝的错误 JSON(仅在 [call] 返回 null 时读取)。 */
    fun lastError(): String
}

class JsRuntimeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 单个插件的 QuickJS 沙箱实例。
 *
 * 线程模型:引擎绑定在一条守护线程上;Java 调用方可在任意线程调用阻塞方法
 * ([start]/[loadScript]/[invokeHook]),内部以一次 runBlocking 派发到引擎线程。
 * [interrupt] 与 [close] 可从其他线程调用。
 */
class JsRuntime private constructor(
    private val memoryLimitBytes: Long,
    private val maxStackBytes: Long,
    private val timeoutMillis: Long,
) : AutoCloseable {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bcpp-js-" + System.nanoTime().toString(16)).apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val engine = AtomicReference<QuickJs?>(null)
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)

    @Volatile
    private var bridge: JsBridge? = null

    val engineVersion: String
        get() = engine.get()?.version ?: ""

    fun isClosed(): Boolean = closed.get()

    fun memoryUsageBytes(): Long = lastMemoryBytes

    @Volatile
    private var lastMemoryBytes: Long = 0L

    /** 创建引擎、安装宿主桥与基础全局对象。只能调用一次。 */
    fun start(bridge: JsBridge) {
        check(!started.getAndSet(true)) { "runtime already started" }
        check(!closed.get()) { "runtime closed" }
        this.bridge = bridge
        guard {
            runBlocking(dispatcher) {
                val q = QuickJs.create(dispatcher)
                q.memoryLimit = memoryLimitBytes
                q.maxStackSize = maxStackBytes
                q.evaluationTimeoutMillis = timeoutMillis
                q.define("__bcpp") {
                    function("call", object : FunctionBinding<String> {
                        override fun invoke(args: Array<Any?>): String {
                            val op = args.getOrNull(0)?.toString() ?: ""
                            val argsJson = args.getOrNull(1)?.toString() ?: "{}"
                            return callBridge(op, argsJson)
                        }
                    })
                    function("log", object : FunctionBinding<String> {
                        override fun invoke(args: Array<Any?>): String {
                            val level = args.getOrNull(0)?.toString() ?: "info"
                            val message = args.getOrNull(1)?.toString() ?: ""
                            bridge.call(
                                "log.write",
                                "{\"level\":" + quote(level) + ",\"message\":" + quote(message) + "}"
                            )
                            return "{}"
                        }
                    })
                }
                engine.set(q)
                q.evaluate<Any?>(PRELUDE, "<bcpp-prelude>")
            }
        }
    }

    /** 载入插件入口脚本。 */
    fun loadScript(source: String, filename: String) {
        requireStarted()
        guard {
            runBlocking(dispatcher) {
                val q = engine.get() ?: throw JsRuntimeException("engine missing")
                q.evaluate<Any?>(source, filename)
                q
            }
        }
    }

    /**
     * 调用插件钩子。返回 JSON 结果字符串;脚本未定义该钩子时返回 null。
     * 脚本抛错/超时/interrupt 一律抛出 [JsRuntimeException]。
     */
    fun invokeHook(name: String, argsJsonArray: String): String? {
        requireStarted()
        val expression = "__bcppInvoke(" + quote(name) + ", " + quote(argsJsonArray) + ")"
        return guard {
            runBlocking(dispatcher) {
                val q = engine.get() ?: throw JsRuntimeException("engine missing")
                val result = q.evaluate<Any?>(expression, "<bcpp-hook>")
                when {
                    result == null -> null
                    result is String && result == MISSING_SENTINEL -> null
                    else -> result.toString()
                }
            }
        }
    }

    /** 中断正在执行的脚本(可从任意线程调用)。 */
    fun interrupt() {
        try {
            engine.get()?.interruptEvaluation()
        } catch (_: Throwable) {
            // 引擎可能已关闭;中断是尽力而为的。
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            runBlocking(dispatcher) {
                val q = engine.getAndSet(null)
                q?.close()
            }
        } catch (_: Throwable) {
            // 忽略关闭期异常
        } finally {
            try {
                dispatcher.close()
            } catch (_: Throwable) {
            }
            executor.shutdownNow()
        }
    }

    private fun callBridge(op: String, argsJson: String): String {
        val b = bridge ?: return "!" + "{\"code\":\"UNAVAILABLE\",\"message\":\"bridge not installed\"}"
        return try {
            val result = b.call(op, argsJson)
            if (result == null) {
                val error = try {
                    b.lastError()
                } catch (_: Throwable) {
                    "{\"code\":\"UNAVAILABLE\",\"message\":\"bridge rejected\"}"
                }
                "!" + error
            } else {
                result
            }
        } catch (t: Throwable) {
            "!" + "{\"code\":\"UNAVAILABLE\",\"message\":" + quote(t.javaClass.simpleName) + "}"
        }
    }

    private fun requireStarted() {
        check(started.get()) { "runtime not started" }
        check(!closed.get()) { "runtime closed" }
    }

    private fun <T> guard(block: () -> T): T {
        return try {
            block()
        } catch (e: JsRuntimeException) {
            throw e
        } catch (e: QuickJsInterruptedException) {
            throw JsRuntimeException("interrupt", e)
        } catch (e: QuickJsException) {
            throw JsRuntimeException("js-error: " + e.message, e)
        } catch (e: Throwable) {
            throw JsRuntimeException("runtime-error: " + e.javaClass.simpleName, e)
        }
    }

    companion object {
        private const val MISSING_SENTINEL = ""

        @JvmStatic
        fun create(memoryLimitBytes: Long, maxStackBytes: Long, timeoutMillis: Long): JsRuntime {
            return JsRuntime(memoryLimitBytes, maxStackBytes, timeoutMillis)
        }

        private fun quote(value: String): String {
            val sb = StringBuilder(value.length + 2)
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '\\' -> sb.append("\\\\")
                    '"' -> sb.append("\\\"")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\u2028' -> sb.append("\\u2028")
                    '\u2029' -> sb.append("\\u2029")
                    else -> if (ch < ' ') sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
                }
            }
            sb.append('"')
            return sb.toString()
        }

        private val PRELUDE: String = """
            (function () {
              var rawCall = __bcpp.call;
              var rawLog = __bcpp.log;
              function str(x) { return x === undefined || x === null ? "" : String(x); }
              var api = {
                call: function (op, argsJson) {
                  var r = rawCall(str(op), argsJson === undefined || argsJson === null ? "{}" : str(argsJson));
                  if (typeof r === "string" && r.charAt(0) === "!") { throw new Error(r.substring(1)); }
                  return r === undefined || r === null ? "{}" : String(r);
                },
                version: 1
              };
              Object.freeze(api);
              globalThis.bcpp = api;
              globalThis.console = Object.freeze({
                log: function () { rawLog("info", Array.prototype.map.call(arguments, str).join(" ")); },
                warn: function () { rawLog("warn", Array.prototype.map.call(arguments, str).join(" ")); },
                error: function () { rawLog("error", Array.prototype.map.call(arguments, str).join(" ")); }
              });
              globalThis.__bcppInvoke = function (name, argsJson) {
                var fn = globalThis[name];
                if (typeof fn !== "function") return "";
                var args = JSON.parse(argsJson);
                var out = fn.apply(null, args);
                return out === undefined || out === null ? "" : String(out);
              };
            })();
        """.trimIndent()
    }
}
