package com.andhook.app

import com.andhook.app.core.DiagnosticsExporter
import com.andhook.app.core.model.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsExporterTest {
    @Test
    fun sanitizedSettingsNeverIncludeMcpToken() {
        val settings = Settings(
            injectMode = "embedded",
            port = 8848,
            embeddedPort = 27043,
            autoAttach = true,
            mcpEnabled = true,
            mcpToken = "super-secret-token-1234567890",
        )
        val summary = DiagnosticsExporter.sanitizedSettings(settings)
        val text = summary.toString()
        assertFalse(text.contains("super-secret-token-1234567890"))
        assertFalse(summary.containsKey("mcpToken"))
        assertEquals(true, summary["mcpTokenConfigured"])
        assertEquals("embedded", summary["injectMode"])
        assertEquals(27043, summary["embeddedPort"])
    }

    @Test
    fun reportContainsSectionsAndRedactsBearerSecrets() {
        val report = DiagnosticsExporter.buildReport(
            generatedAt = 1766300000000L,
            appVersion = "0.2.8",
            device = mapOf("model" to "Pixel", "androidVersion" to "16"),
            status = mapOf("injectMode" to "external", "server" to mapOf("connected" to true)),
            settings = mapOf("autoAttach" to true, "mcpTokenConfigured" to true),
            diagnostics = mapOf("server" to mapOf("ok" to true)),
            apps = listOf(mapOf("pkg" to "com.demo.one", "lastError" to "attach failed")),
            processMatch = listOf(mapOf("pkg" to "com.demo.one", "matchedPids" to listOf(4321))),
            processes = listOf(mapOf("pid" to 4321, "name" to "com.demo.one")),
            engineLog = "01-01 12:00:00.000 INFO Authorization: Bearer secret-token-value\n01-01 12:00:01.000 ERROR attach failed",
            scriptLogs = listOf(mapOf("level" to "error", "message" to "boom")),
            errors = listOf(mapOf("type" to "ERROR", "result" to "err")),
        )
        assertTrue(report.contains("AndHook 诊断报告"))
        assertTrue(report.contains("appVersion: 0.2.8"))
        assertTrue(report.contains("[设备与应用]"))
        assertTrue(report.contains("[引擎状态]"))
        assertTrue(report.contains("[设置（已脱敏）]"))
        assertTrue(report.contains("[运行诊断]"))
        assertTrue(report.contains("[应用配置与进程匹配]"))
        assertTrue(report.contains("[进程列表]"))
        assertTrue(report.contains("[引擎日志]"))
        assertTrue(report.contains("[最近脚本日志]"))
        assertTrue(report.contains("[最近错误记录]"))
        assertTrue(report.contains("attach failed"))
        assertTrue(report.contains("Bearer ***"))
        assertFalse(report.contains("secret-token-value"))
    }
}
