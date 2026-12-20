package com.andhook.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.andhook.app.MainActivity
import com.andhook.app.R
import com.andhook.app.core.HookFacade

/**
 * Foreground service (START_STICKY) hosting the engine: HookFacade owns
 * FridaEngine / ServerManager / TargetWatcher / ScriptManager / RecordSink /
 * McpServer (DESIGN §4.1).
 */
class HookCoreService : Service() {

    companion object {
        const val CHANNEL_ID = "andhook_core"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.andhook.app.action.START_SERVICE"

        @Volatile
        var facade: HookFacade? = null
            private set

        fun start(context: Context) {
            val intent = Intent(context, HookCoreService::class.java).setAction(ACTION_START)
            runCatching { context.startForegroundService(intent) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val f = HookFacade(applicationContext)
        facade = f
        startInForeground()
        runCatching { f.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { facade?.close() }
        facade = null
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun startInForeground() {
        val intent = Intent(this, MainActivity::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(this, 0, intent, flags)
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_stat_andhook)
            .setContentIntent(pi)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}