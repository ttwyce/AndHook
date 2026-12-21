package com.andhook.app.core.frida

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** Thrown when a frida-core native call fails. */
class FridaException(message: String) : Exception(message)

/**
 * Raw JNI binding for `libfrida_jni.so` (see `android/app/src/main/cpp/frida_jni.c`).
 *
 * All functions are thin wrappers around the blocking `*_sync` frida-core API and
 * must be invoked from a single background thread (the facade executor).
 * Script messages and session detach events arrive on frida's GLib thread and are
 * forwarded to registered [Listener]s.
 */
object FridaNative {
    private const val TAG = "AndHookFrida"

    interface Listener {
        fun onNativeScriptMessage(scriptId: Long, message: String, data: ByteArray?)
        fun onNativeSessionDetached(sessionId: Long, reason: Int, crashJson: String)
    }

    data class NativeDevice(val deviceId: Long, val key: String, val name: String, val fridaId: String)

    data class NativeApp(val identifier: String, val name: String, val pid: Int)

    data class NativeProcess(val pid: Int, val name: String)

    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var loadError: String? = null

    @Volatile
    private var initialized = false

    @Volatile
    private var clientVersion: String = "unknown"

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (libraryLoaded) return true
        if (loadError != null) return false
        return try {
            System.loadLibrary("frida_jni")
            libraryLoaded = true
            true
        } catch (t: Throwable) {
            loadError = t.message ?: t.javaClass.simpleName
            Log.e(TAG, "System.loadLibrary(frida_jni) failed", t)
            false
        }
    }

    fun loadError(): String? = loadError

    fun isAvailable(): Boolean = ensureLoaded()

    @Synchronized
    fun initialize(): String {
        if (initialized) return clientVersion
        if (!ensureLoaded()) {
            throw FridaException("frida native library unavailable: ${loadError ?: "unknown"}")
        }
        clientVersion = nativeInit()
        initialized = true
        return clientVersion
    }

    fun isInitialized(): Boolean = initialized

    fun clientVersion(): String = clientVersion

    fun lastError(): String {
        if (!ensureLoaded()) return loadError ?: "frida native library unavailable"
        return try {
            nativeLastError() ?: "unknown frida error"
        } catch (t: Throwable) {
            t.message ?: "unknown frida error"
        }
    }

    // ---- JNI callbacks (invoked from frida's GLib thread) -----------------

    @JvmStatic
    fun onNativeMessage(scriptId: Long, message: ByteArray?, data: ByteArray?) {
        val text = try {
            message?.toString(Charsets.UTF_8) ?: "{}"
        } catch (t: Throwable) {
            "{}"
        }
        for (listener in listeners) {
            try {
                listener.onNativeScriptMessage(scriptId, text, data)
            } catch (t: Throwable) {
                Log.w(TAG, "script message listener failed", t)
            }
        }
    }

    @JvmStatic
    fun onNativeDetached(sessionId: Long, reason: Int, crashJson: ByteArray?) {
        val text = try {
            crashJson?.toString(Charsets.UTF_8) ?: "{}"
        } catch (t: Throwable) {
            "{}"
        }
        for (listener in listeners) {
            try {
                listener.onNativeSessionDetached(sessionId, reason, text)
            } catch (t: Throwable) {
                Log.w(TAG, "detach listener failed", t)
            }
        }
    }

    // ---- Device management ------------------------------------------------

    fun addRemoteDevice(address: String): Long {
        initialize()
        val id = nativeAddRemoteDevice(address)
        if (id < 0) throw FridaException(lastError())
        return id
    }

    fun removeDevice(deviceId: Long): Boolean {
        if (!ensureLoaded()) return false
        return nativeRemoveDevice(deviceId)
    }

    fun enumerateDevices(): List<NativeDevice> {
        val raw = nativeEnumerateDevices() ?: throw FridaException(lastError())
        val array = JSONArray(raw)
        val result = ArrayList<NativeDevice>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            result.add(
                NativeDevice(
                    deviceId = o.optLong("deviceId"),
                    key = o.optString("key"),
                    name = o.optString("name"),
                    fridaId = o.optString("fridaId"),
                )
            )
        }
        return result
    }

    fun deviceParameters(deviceId: Long): Map<String, String> {
        val raw = nativeGetDeviceParameters(deviceId) ?: throw FridaException(lastError())
        val obj = JSONObject(raw)
        val result = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            result[k] = obj.opt(k)?.toString() ?: ""
        }
        return result
    }

    fun enumerateApplications(deviceId: Long): List<NativeApp> {
        val raw = nativeEnumerateApplications(deviceId) ?: throw FridaException(lastError())
        val array = JSONArray(raw)
        val result = ArrayList<NativeApp>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            result.add(
                NativeApp(
                    identifier = o.optString("identifier"),
                    name = o.optString("name"),
                    pid = o.optInt("pid"),
                )
            )
        }
        return result
    }

    fun enumerateProcesses(deviceId: Long): List<NativeProcess> {
        val raw = nativeEnumerateProcesses(deviceId) ?: throw FridaException(lastError())
        val array = JSONArray(raw)
        val result = ArrayList<NativeProcess>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            result.add(NativeProcess(pid = o.optInt("pid"), name = o.optString("name")))
        }
        return result
    }

    // ---- Sessions ---------------------------------------------------------

    fun attach(deviceId: Long, pid: Int): Long {
        if (!initialized) initialize()
        val sessionId = nativeAttach(deviceId, pid)
        if (sessionId < 0) throw FridaException(lastError())
        return sessionId
    }

    fun detach(sessionId: Long): Boolean = ensureLoaded() && nativeDetach(sessionId)

    /** Non-blocking native cleanup for a session we are about to kill (relaunch). */
    fun dropSession(sessionId: Long): Boolean = ensureLoaded() && runCatching { nativeDropSession(sessionId) }.getOrDefault(false)

    /** True when the native Frida session no longer exists or its transport has been detached. */
    fun sessionIsDetached(sessionId: Long): Boolean {
        if (!ensureLoaded()) return true
        return try {
            nativeSessionIsDetached(sessionId)
        } catch (t: Throwable) {
            true
        }
    }

    fun spawn(deviceId: Long, program: String): Int {
        if (!initialized) initialize()
        val pid = nativeSpawn(deviceId, program)
        if (pid <= 0) throw FridaException(lastError())
        return pid
    }

    fun resume(deviceId: Long, pid: Int): Boolean {
        if (!nativeResume(deviceId, pid)) throw FridaException(lastError())
        return true
    }

    fun kill(deviceId: Long, pid: Int): Boolean {
        if (!nativeKill(deviceId, pid)) throw FridaException(lastError())
        return true
    }

    // ---- Scripts ----------------------------------------------------------

    fun createScript(sessionId: Long, source: String, name: String): Long {
        val scriptId = nativeCreateScript(sessionId, source, name)
        if (scriptId < 0) throw FridaException(lastError())
        return scriptId
    }

    fun loadScript(scriptId: Long): Boolean {
        if (!nativeLoadScript(scriptId)) throw FridaException(lastError())
        return true
    }

    fun unloadScript(scriptId: Long): Boolean = ensureLoaded() && nativeUnloadScript(scriptId)

    fun destroyScript(scriptId: Long): Boolean = ensureLoaded() && nativeDestroyScript(scriptId)

    // ---- Native methods (JNI names: Java_com_andhook_app_core_frida_FridaNative_*) ----

    private external fun nativeInit(): String

    private external fun nativeVersion(): String

    private external fun nativeLastError(): String

    private external fun nativeAddRemoteDevice(address: String): Long

    private external fun nativeRemoveDevice(deviceId: Long): Boolean

    private external fun nativeEnumerateDevices(): String?

    private external fun nativeGetDeviceParameters(deviceId: Long): String?

    private external fun nativeEnumerateApplications(deviceId: Long): String?

    private external fun nativeEnumerateProcesses(deviceId: Long): String?

    private external fun nativeAttach(deviceId: Long, pid: Int): Long

    private external fun nativeDetach(sessionId: Long): Boolean

    private external fun nativeSessionIsDetached(sessionId: Long): Boolean

    private external fun nativeDropSession(sessionId: Long): Boolean

    private external fun nativeSpawn(deviceId: Long, program: String): Int

    private external fun nativeResume(deviceId: Long, pid: Int): Boolean

    private external fun nativeKill(deviceId: Long, pid: Int): Boolean

    private external fun nativeCreateScript(sessionId: Long, source: String, name: String): Long

    private external fun nativeLoadScript(scriptId: Long): Boolean

    private external fun nativeUnloadScript(scriptId: Long): Boolean

    private external fun nativeDestroyScript(scriptId: Long): Boolean
}