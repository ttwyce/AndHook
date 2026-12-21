package com.andhook.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import com.andhook.app.core.CorePlugin
import com.andhook.app.service.HookCoreService
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.io.IOException

class MainActivity : FlutterActivity() {

    private var pendingPickResult: MethodChannel.Result? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { HookCoreService.start(applicationContext) }
        requestNotificationPermissionIfNeeded()
    }

    /** Android 13+ hides the foreground-service notification until POST_NOTIFICATIONS is granted. */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            runCatching {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_POST_NOTIFICATIONS)
            }
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        CorePlugin.attach(flutterEngine, applicationContext)
        val picker = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL_FILE_PICKER)
        picker.setMethodCallHandler { call, result ->
            when (call.method) {
                "pickScripts" -> openScriptPicker(result)
                else -> result.notImplemented()
            }
        }
    }

    private fun openScriptPicker(result: MethodChannel.Result) {
        if (pendingPickResult != null) {
            result.error("BUSY", "文件选择器已经在打开", null)
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        pendingPickResult = result
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_PICK_SCRIPT)
        } catch (t: Throwable) {
            pendingPickResult = null
            result.error("NO_PICKER", t.message ?: "无法打开文件选择器", null)
        }
    }

    @Deprecated("Handled here to avoid adding a third-party file picker dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK_SCRIPT) return
        val callback = pendingPickResult ?: return
        pendingPickResult = null
        if (resultCode != Activity.RESULT_OK || data == null) {
            callback.success(emptyList<Map<String, Any?>>())
            return
        }
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        if (uris.isEmpty()) {
            callback.success(emptyList<Map<String, Any?>>())
            return
        }
        Thread {
            val out = ArrayList<Map<String, Any?>>()
            for (uri in uris.take(MAX_IMPORT_FILES)) {
                val name = displayName(uri) ?: uri.lastPathSegment ?: "imported.js"
                try {
                    val bytes = readLimited(uri, MAX_SCRIPT_BYTES)
                    if (bytes.any { it == 0.toByte() }) {
                        out.add(mapOf("name" to name, "error" to "不是文本文件"))
                        continue
                    }
                    val code = String(bytes, Charsets.UTF_8)
                    if (code.isBlank()) {
                        out.add(mapOf("name" to name, "error" to "文件内容为空"))
                    } else {
                        out.add(mapOf("name" to name, "code" to code))
                    }
                } catch (t: Throwable) {
                    out.add(mapOf("name" to name, "error" to (t.message ?: "读取文件失败")))
                }
            }
            Handler(Looper.getMainLooper()).post { callback.success(out) }
        }.start()
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return@use c.getString(idx)
            }
            null
        }
    }.getOrNull()

    private fun readLimited(uri: Uri, maxBytes: Int): ByteArray {
        val input = contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) throw IOException("文件超过 ${maxBytes / 1024} KB 限制")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    override fun onDestroy() {
        pendingPickResult?.error("CANCELLED", "页面已关闭", null)
        pendingPickResult = null
        super.onDestroy()
    }

    private companion object {
        const val REQUEST_POST_NOTIFICATIONS = 1001
        const val REQUEST_PICK_SCRIPT = 2002
        const val CHANNEL_FILE_PICKER = "andhook/file_picker"
        const val MAX_IMPORT_FILES = 20
        const val MAX_SCRIPT_BYTES = 1024 * 1024
    }
}
