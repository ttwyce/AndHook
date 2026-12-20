package com.andhook.app.core.hook

import com.andhook.app.core.model.AppConfig
import com.andhook.app.core.model.Settings

/** Composes the per-app "generated" Frida script from HookConfig list + extension switches + optional net capture. */
object HookSource {
    fun generate(cfg: AppConfig, settings: Settings, netCapture: Boolean = false): String {
        val parts = ArrayList<String>()
        val hooksJs = JsGenerator.generate(cfg.hooks)
        if (cfg.hooks.any { it.enable }) parts.add(hooksJs)
        val extJs = ExtensionJs.generate(cfg.extensions, settings)
        if (extJs.isNotBlank()) parts.add(extJs)
        if (netCapture) parts.add(NetCaptureJs.generate())
        if (parts.isEmpty()) return ""
        return parts.joinToString("\n")
    }
}