package com.andhook.app

import com.andhook.app.core.fromJsonValue
import com.andhook.app.core.hook.ExtensionCatalog
import com.andhook.app.core.toChannelValue
import com.andhook.app.core.toMap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelValueTest {

    private fun walk(v: Any?, path: String = "$") {
        assertFalse("JSONObject leaked at $path", v is JSONObject)
        assertFalse("JSONArray leaked at $path", v is JSONArray)
        when (v) {
            is Map<*, *> -> for ((k, value) in v) {
                assertTrue("non-string map key at $path: ${k?.javaClass}", k is String)
                walk(value, "$path.$k")
            }
            is List<*> -> v.forEachIndexed { i, value -> walk(value, "$path[$i]") }
        }
    }

    @Test
    fun toChannelValueConvertsNestedJsonToPlainCollections() {
        val raw = mapOf(
            "ext" to JSONObject().put("recordSettings", JSONObject().put("enable", true)).put("arr", JSONArray().put(1).put("x")),
            "list" to listOf(42, true, "s"),
        )
        val safe = toChannelValue(raw)
        walk(safe)
        val ext = (safe as Map<*, *>)["ext"] as Map<*, *>
        assertEquals(true, (ext["recordSettings"] as Map<*, *>)["enable"])
        assertEquals(listOf(1, "x"), ext["arr"])
    }

    @Test
    fun extensionCatalogDescribeValuesAreChannelSafe() {
        val norm = ExtensionCatalog.normalize(JSONObject())
        val desc = ExtensionCatalog.describe(norm)
        val payload = toChannelValue(mapOf("extensions" to norm.toMap(), "catalog" to desc))
        walk(payload)
        val switches = ((payload as Map<*, *>)["catalog"] as Map<*, *>)["switches"] as List<*>
        val recordSettings = switches.map { it as Map<*, *> }.first { it["key"] == "recordSettings" }
        assertTrue(recordSettings["value"] is Map<*, *>)
        assertEquals(false, (recordSettings["value"] as Map<*, *>)["enable"])
        // raw describe output should already be plain maps (fix at source as well)
        val rawSwitches = desc["switches"] as List<*>
        walk(rawSwitches)
        assertEquals(desc["values"], toChannelValue(norm.toMap()))
        // fromJsonValue of an absent key stays null
        assertEquals(null, fromJsonValue(JSONObject.NULL))
    }
}
