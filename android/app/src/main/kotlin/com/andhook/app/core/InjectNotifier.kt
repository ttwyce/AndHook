package com.andhook.app.core

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import com.andhook.app.MainActivity
import com.andhook.app.R

/**
 * User-visible confirmation shown once a target app has been injected (session created
 * and scripts loaded). Uses a HIGH-importance notification channel so it appears as a
 * heads-up popup even while AndHook is in the background; falls back to a Toast when
 * notification permission is not available.
 */
object InjectNotifier {
    const val CHANNEL_ID = "andhook_inject_result"
    const val NOTIFICATION_ID = 2001

    fun successTitle(): String = "注入成功"

    fun successText(appName: String, pkg: String, pid: Int, scriptCount: Int, mode: String): String {
        val label = appName.trim().ifBlank { pkg }
        val modeName = when (mode) {
            "spawn" -> "spawn"
            "watcher" -> "自动重挂"
            "manual" -> "手动注入"
            "test" -> "试跑"
            else -> mode.ifBlank { "注入" }
        }
        return "$label · PID $pid · $scriptCount 个脚本 · $modeName"
    }

    fun notifySuccess(
        context: Context,
        appName: String,
        pkg: String,
        pid: Int,
        scriptCount: Int,
        mode: String,
    ) {
        runCatching {
            val label = appName.trim().ifBlank { pkg }
            val text = successText(appName, pkg, pid, scriptCount, mode)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureChannel(context, nm)
            if (canNotify(context, nm)) {
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val pi = PendingIntent.getActivity(context, 0, intent, flags)
                val notification = Notification.Builder(context, CHANNEL_ID)
                    .setContentTitle(successTitle())
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(R.drawable.ic_stat_andhook)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(false)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .build()
                nm.notify(NOTIFICATION_ID, notification)
            } else {
                Toast.makeText(context, "注入成功：$label (PID $pid)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun ensureChannel(context: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "注入结果提示",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "目标应用注入成功时弹出提示"
            enableVibration(true)
            setShowBadge(true)
        }
        nm.createNotificationChannel(channel)
    }

    private fun canNotify(context: Context, nm: NotificationManager): Boolean {
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }
}
