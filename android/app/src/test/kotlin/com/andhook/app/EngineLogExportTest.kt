package com.andhook.app

import com.andhook.app.core.EngineLog
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EngineLogExportTest {
    @Test
    fun exportTextReadsDailyFilesChronologicallyAndKeepsTail() {
        val dir = Files.createTempDirectory("andhook-log-test").toFile()
        try {
            File(dir, "engine-20260101.log").writeText("a\nb\n")
            File(dir, "engine-20260102.log").writeText("c\nd\n")
            val log = EngineLog(dir, capacity = 10)
            assertEquals("a\nb\nc\nd", log.exportText(maxLines = 100))
            assertEquals("b\nc\nd", log.exportText(maxLines = 3))
        } finally {
            dir.deleteRecursively()
        }
    }
}
