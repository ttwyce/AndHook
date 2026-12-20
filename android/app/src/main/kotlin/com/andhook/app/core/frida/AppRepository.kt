package com.andhook.app.core.frida

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

/** Installed application lookup via PackageManager (DESIGN §3.1). */
class AppRepository(private val context: Context) {

    data class InstalledApp(
        val pkg: String,
        val label: String,
        val system: Boolean,
        val versionName: String,
        val uid: Int,
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "pkg" to pkg,
            "label" to label,
            "system" to system,
            "versionName" to versionName,
            "uid" to uid,
        )
    }

    @Suppress("DEPRECATION")
    private fun allPackages(): List<android.content.pm.PackageInfo> = try {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getInstalledPackages(0)
        }
    } catch (t: Throwable) {
        emptyList()
    }

    fun listInstalled(includeSystem: Boolean = false, limit: Int = 500): List<InstalledApp> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val out = ArrayList<InstalledApp>()
        for (pi in allPackages()) {
            val ai = pi.applicationInfo ?: continue
            val pkg = pi.packageName
            if (pkg == selfPkg) continue
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem && !includeSystem) continue
            val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pkg)
            out.add(InstalledApp(pkg, label, isSystem, pi.versionName ?: "", ai.uid))
        }
        return out
            .sortedWith(compareBy({ it.label.lowercase() }, { it.pkg }))
            .take(limit.coerceIn(1, 2000))
    }

    fun labelOf(pkg: String): String = try {
        val pm = context.packageManager
        val ai = if (Build.VERSION.SDK_INT >= 33) {
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0)
        }
        ai.loadLabel(pm).toString()
    } catch (t: Throwable) {
        ""
    }

    fun isInstalled(pkg: String): Boolean = try {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(pkg, 0)
        }
        true
    } catch (t: Throwable) {
        false
    }
}