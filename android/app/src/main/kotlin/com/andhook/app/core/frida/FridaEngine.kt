package com.andhook.app.core.frida

import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Synchronous, thread-agnostic front door for frida-core.
 *
 * Callers (the facade executor) own all bookkeeping of pkg/pid/session/script ids;
 * this class only guarantees native calls are made in the right order and
 * translates failures into [FridaException].
 *
 * Native callbacks (`message`, `detached`) are delivered on frida's GLib thread
 * and broadcast to registered [EventListener]s on that thread.
 */
class FridaEngine(private val logger: (String) -> Unit = {}) {

    interface EventListener {
        fun onScriptMessage(scriptId: Long, message: String, data: ByteArray?)
        fun onSessionDetached(sessionId: Long, reason: Int, crashJson: String)
    }

    private val listeners = CopyOnWriteArrayList<EventListener>()

    private val nativeBridge = object : FridaNative.Listener {
        override fun onNativeScriptMessage(scriptId: Long, message: String, data: ByteArray?) {
            for (l in listeners) {
                try {
                    l.onScriptMessage(scriptId, message, data)
                } catch (t: Throwable) {
                    logger("script message handler failed: ${t.message}")
                }
            }
        }

        override fun onNativeSessionDetached(sessionId: Long, reason: Int, crashJson: String) {
            for (l in listeners) {
                try {
                    l.onSessionDetached(sessionId, reason, crashJson)
                } catch (t: Throwable) {
                    logger("detach handler failed: ${t.message}")
                }
            }
        }
    }

    fun addEventListener(listener: EventListener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeEventListener(listener: EventListener) {
        listeners.remove(listener)
    }

    /** Loads libfrida_jni (if needed) and starts frida's main context. Idempotent. */
    @Synchronized
    fun ensureInit(): String {
        val version = FridaNative.initialize()
        if (!listenersAttached) {
            FridaNative.addListener(nativeBridge)
            listenersAttached = true
            logger("frida-core $version ready")
        }
        return version
    }

    private var listenersAttached = false

    /** Client (frida-core) version string, e.g. "17.32.1". */
    fun clientVersion(): String = FridaNative.clientVersion()

    fun isNativeAvailable(): Boolean = FridaNative.isAvailable()

    fun loadError(): String? = FridaNative.loadError()

    // ---- Devices ----------------------------------------------------------

    /** Registers a remote frida-server endpoint (`host:port`) and returns the native device id. */
    fun addRemoteDevice(address: String): Long {
        ensureInit()
        val id = FridaNative.addRemoteDevice(address)
        logger("remote device $address connected (deviceId=$id)")
        return id
    }

    fun removeDevice(deviceId: Long): Boolean = FridaNative.removeDevice(deviceId)

    fun enumerateDevices(): List<FridaNative.NativeDevice> = FridaNative.enumerateDevices()

    fun deviceParameters(deviceId: Long): JSONObject = JSONObject(FridaNative.deviceParameters(deviceId))

    fun enumerateApplications(deviceId: Long): List<FridaNative.NativeApp> =
        FridaNative.enumerateApplications(deviceId)

    fun enumerateProcesses(deviceId: Long): List<FridaNative.NativeProcess> =
        FridaNative.enumerateProcesses(deviceId)

    // ---- Sessions ---------------------------------------------------------

    fun attach(deviceId: Long, pid: Int): Long {
        ensureInit()
        return FridaNative.attach(deviceId, pid)
    }

    fun detach(sessionId: Long): Boolean = FridaNative.detach(sessionId)

    fun sessionIsDetached(sessionId: Long): Boolean = FridaNative.sessionIsDetached(sessionId)

    fun dropSession(sessionId: Long): Boolean = FridaNative.dropSession(sessionId)

    fun spawn(deviceId: Long, program: String): Int {
        ensureInit()
        return FridaNative.spawn(deviceId, program)
    }

    fun resume(deviceId: Long, pid: Int): Boolean = FridaNative.resume(deviceId, pid)

    fun kill(deviceId: Long, pid: Int): Boolean = FridaNative.kill(deviceId, pid)

    // ---- Scripts ----------------------------------------------------------

    /**
     * Creates a QJS script on [sessionId] and loads it; on failure the script is destroyed.
     * [onCreated] runs after the native script exists but before it executes, so callers
     * that need to intercept early messages (test-run capture) can register the id first.
     */
    fun loadScript(sessionId: Long, source: String, name: String, onCreated: (Long) -> Unit = {}): Long {
        val scriptId = FridaNative.createScript(sessionId, source, name)
        try {
            onCreated(scriptId)
            FridaNative.loadScript(scriptId)
        } catch (t: Throwable) {
            FridaNative.destroyScript(scriptId)
            throw t
        }
        return scriptId
    }

    fun unloadScript(scriptId: Long): Boolean = FridaNative.unloadScript(scriptId)

    fun destroyScript(scriptId: Long): Boolean = FridaNative.destroyScript(scriptId)
}