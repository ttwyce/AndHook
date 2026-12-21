package com.andhook.app.core.frida

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream

/** Installed application lookup via PackageManager (DESIGN §3.1). */
class AppRepository(private val context: Context) {

    data class InstalledApp(
        val pkg: String,
        val label: String,
        val system: Boolean,
        val versionName: String,
        val uid: Int,
        val icon: String = "",
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "pkg" to pkg,
            "label" to label,
            "system" to system,
            "versionName" to versionName,
            "uid" to uid,
            "icon" to icon,
        )
    }

    private val iconCacheLock = Any()
    private val iconCache = object : LruCache<String, String>(512) {}
    private val installedCacheLock = Any()
    private val installedCache = HashMap<Boolean, Pair<Long, List<InstalledApp>>>()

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

    private fun versionKey(pi: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()

    /** Renders the app icon to a small PNG (base64) once per package version. */
    private fun iconBase64(pm: PackageManager, pi: android.content.pm.PackageInfo): String {
        val key = "${pi.packageName}@${versionKey(pi)}"
        synchronized(iconCacheLock) { iconCache.get(key) }?.let { return it }
        val encoded = runCatching {
            val ai = pi.applicationInfo ?: return@runCatching ""
            val drawable = ai.loadIcon(pm)
            val bmp = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, ICON_SIZE, ICON_SIZE)
            drawable.draw(canvas)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault("")
        synchronized(iconCacheLock) { iconCache.put(key, encoded) }
        return encoded
    }

    private fun buildInstalled(includeSystem: Boolean, limit: Int, includeIcons: Boolean): List<InstalledApp> {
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
            out.add(
                InstalledApp(
                    pkg, label, isSystem, pi.versionName ?: "", ai.uid,
                    if (includeIcons) iconBase64(pm, pi) else "",
                )
            )
        }
        return out
            .sortedWith(compareBy({ it.label.lowercase() }, { it.pkg }))
            .take(limit.coerceIn(1, 2000))
    }

    /**
     * Lists installed apps. When [includeIcons] is false the result is cached
     * briefly as lightweight metadata so status-driven UI refreshes do not
     * enumerate PackageManager or encode PNG icons again.
     */
    fun listInstalled(includeSystem: Boolean = false, limit: Int = 500, includeIcons: Boolean = true): List<InstalledApp> {
        if (includeIcons) return buildInstalled(includeSystem, limit, includeIcons = true)
        val now = System.currentTimeMillis()
        val cached = synchronized(installedCacheLock) {
            installedCache[includeSystem]?.takeIf { now - it.first < INSTALLED_CACHE_TTL_MS }?.second
        }
        if (cached != null) return cached.take(limit.coerceIn(1, 2000))
        val built = buildInstalled(includeSystem, 2000, includeIcons = false)
        synchronized(installedCacheLock) { installedCache[includeSystem] = now to built }
        return built.take(limit.coerceIn(1, 2000))
    }

    fun iconOf(pkg: String): String = try {
        val pm = context.packageManager
        val pi = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, 0)
        }
        iconBase64(pm, pi)
    } catch (t: Throwable) {
        ""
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

    companion object {
        private const val ICON_SIZE = 96
        private const val INSTALLED_CACHE_TTL_MS = 5_000L
    }
}
