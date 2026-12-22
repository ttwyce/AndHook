package com.andhook.app.core

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Read-only provider that lets the system share sheet read exported diagnostic files. */
class LogShareProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File {
        val segments = uri.pathSegments
        val isDex = segments.size == 2 && segments[0] == "dex"
        val isLogExport = segments.size == 2 && segments[0] == "logs"
        val isRecordExport = segments.size == 2 && segments[0] == "records"
        val name = if (isDex || isLogExport || isRecordExport) segments[1] else (uri.lastPathSegment ?: throw FileNotFoundException("missing file name"))
        if (name.isEmpty() || name.contains('/') || name.contains("..")) {
            throw FileNotFoundException("invalid file name")
        }
        val ctx = context ?: throw FileNotFoundException("no context")
        val dir = when {
            isDex -> File(ctx.cacheDir, "dump_export")
            isLogExport -> File(ctx.cacheDir, "log_exports")
            isRecordExport -> File(ctx.cacheDir, "record_exports")
            else -> File(ctx.cacheDir, "diagnostics")
        }
        val file = File(dir, name)
        if (!file.exists() || !file.isFile) throw FileNotFoundException(name)
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only provider")
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String {
        val name = uri.lastPathSegment.orEmpty().lowercase()
        return when {
            uri.pathSegments.firstOrNull() == "dex" && name.endsWith(".zip") -> "application/zip"
            uri.pathSegments.firstOrNull() == "dex" -> "application/octet-stream"
            name.endsWith(".jsonl") -> "application/x-ndjson"
            name.endsWith(".json") -> "application/json"
            else -> "text/plain"
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = fileFor(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row: Array<Any?> = cols.map { col ->
            val value: Any? = when (col) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
            value
        }.toTypedArray()
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
