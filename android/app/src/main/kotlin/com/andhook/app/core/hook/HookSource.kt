package com.andhook.app.core.hook

import com.andhook.app.core.model.AppConfig
import com.andhook.app.core.model.Settings

/** Composes the per-app "generated" Frida script from HookConfig list + extension switches (DESIGN §7, §3.3). */
object HookSource {
    fun generate(cfg: AppConfig, settings: Settings): String {
        val parts = ArrayList<String>()
        val hooksJs = JsGenerator.generate(cfg.hooks)
        if (cfg.hooks.any { it.enable }) parts.add(hooksJs)
        val extJs = ExtensionJs.generate(cfg.extensions, settings)
        if (extJs.isNotBlank()) parts.add(extJs)
        if (parts.isEmpty()) return ""
        return parts.joinToString("\n")
    }
}
