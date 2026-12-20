package com.andhook.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.andhook.app.core.ConfigStore
import java.io.File

/** Starts HookCoreService after boot when `settings.autostart` is enabled (DESIGN §8). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED && intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = runCatching {
            ConfigStore(File(context.filesDir, "config")).loadSettings()
        }.getOrNull() ?: return
        if (settings.autostart) {
            runCatching { HookCoreService.start(context) }
        }
    }
}