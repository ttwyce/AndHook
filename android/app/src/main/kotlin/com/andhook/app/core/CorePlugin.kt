package com.andhook.app.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.andhook.app.service.HookCoreService
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Glue between Flutter (MethodChannel `andhook/core`, EventChannel
 * `andhook/events`) and [HookFacade]. Replies and events are delivered on the
 * main looper; facade work happens on the facade's serial executor.
 */
class CorePlugin private constructor(
    private val appContext: Context,
    messenger: io.flutter.plugin.common.BinaryMessenger,
) : MethodChannel.MethodCallHandler, EventChannel.StreamHandler {

    private val methodChannel = MethodChannel(messenger, "andhook/core")
    private val eventChannel = EventChannel(messenger, "andhook/events")
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callExecutor = Executors.newCachedThreadPool()

    @Volatile
    private var sink: EventChannel.EventSink? = null

    /** Guards against stale retry callbacks after cancel/re-listen. Main-thread confined. */
    private var listenGeneration = 0

    private val listener: (Map<String, Any?>) -> Unit = { ev ->
        val safe = toChannelValue(ev)
        mainHandler.post { runCatching { sink?.success(safe) } }
    }

    companion object {
        const val METHOD_CHANNEL = "andhook/core"
        const val EVENT_CHANNEL = "andhook/events"
        private const val LISTEN_RETRY_MS = 100L
        private const val MAX_LISTEN_RETRIES = 100 // ~10s while HookCoreService starts

        fun attach(engine: FlutterEngine, context: Context) {
            val plugin = CorePlugin(context.applicationContext, engine.dartExecutor.binaryMessenger)
            plugin.methodChannel.setMethodCallHandler(plugin)
            plugin.eventChannel.setStreamHandler(plugin)
        }
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val args = try {
            toJsonObject(call.arguments as? Map<String, Any?>)
        } catch (t: Throwable) {
            result.error("BAD_ARGS", t.message, null)
            return
        }
        callExecutor.execute {
            val facade = HookCoreService.facade ?: waitForFacade(3000)
            if (facade == null) {
                mainHandler.post { result.error("SERVICE_NOT_READY", "HookCoreService is not running", null) }
                return@execute
            }
            try {
                val r = toChannelValue(facade.dispatch(call.method, args))
                mainHandler.post { result.success(r) }
            } catch (e: CoreException) {
                mainHandler.post { result.error(e.code, e.message, e.hint) }
            } catch (t: Throwable) {
                mainHandler.post { result.error("INTERNAL", t.message ?: t.toString(), null) }
            }
        }
    }

    private fun waitForFacade(timeoutMs: Long): HookFacade? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            HookCoreService.facade?.let { return it }
            runCatching { Thread.sleep(50) }
        }
        return HookCoreService.facade
    }

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        sink = events
        val generation = ++listenGeneration
        attachListener(generation, 0)
    }

    /**
     * The service (and its [HookCoreService.facade]) may still be starting when Flutter
     * subscribes to the EventChannel. Retry briefly instead of silently losing all events.
     */
    private fun attachListener(generation: Int, attempt: Int) {
        if (generation != listenGeneration) return
        val facade = HookCoreService.facade
        if (facade != null) {
            // EventChannel may call onListen more than once (one per Dart listener on the
            // broadcast stream); keep exactly one bus registration.
            facade.eventBus.removeListener(listener)
            facade.eventBus.addListener(listener)
            pushInitialStatus(generation, facade)
            return
        }
        if (attempt < MAX_LISTEN_RETRIES) {
            mainHandler.postDelayed({ attachListener(generation, attempt + 1) }, LISTEN_RETRY_MS)
        }
    }

    /**
     * statusMap() may touch root/embedded checks (su); compute it on the facade queue,
     * never on the main thread while EventChannel.onListen is running.
     */
    private fun pushInitialStatus(generation: Int, facade: HookFacade) {
        callExecutor.execute {
            val status = runCatching { toChannelValue(facade.dispatch("getStatus", JSONObject())) }.getOrNull() ?: return@execute
            mainHandler.post {
                if (generation != listenGeneration) return@post
                runCatching { sink?.success(mapOf("type" to "status", "data" to status)) }
            }
        }
    }

    override fun onCancel(arguments: Any?) {
        listenGeneration++
        sink = null
        HookCoreService.facade?.eventBus?.removeListener(listener)
    }
}