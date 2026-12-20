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

    private val listener: (Map<String, Any?>) -> Unit = { ev ->
        mainHandler.post { runCatching { sink?.success(ev) } }
    }

    companion object {
        const val METHOD_CHANNEL = "andhook/core"
        const val EVENT_CHANNEL = "andhook/events"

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
                val r = facade.dispatch(call.method, args)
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
        val facade = HookCoreService.facade
        if (facade != null) {
            facade.eventBus.addListener(listener)
            mainHandler.post { runCatching { events?.success(mapOf("type" to "status", "data" to facade.statusMap())) } }
        }
    }

    override fun onCancel(arguments: Any?) {
        sink = null
        HookCoreService.facade?.eventBus?.removeListener(listener)
    }
}