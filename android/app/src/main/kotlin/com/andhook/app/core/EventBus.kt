package com.andhook.app.core

import java.util.concurrent.CopyOnWriteArrayList

/** Fan-out of engine events to the Flutter EventChannel (and any other listener). */
class EventBus {
    private val listeners = CopyOnWriteArrayList<(Map<String, Any?>) -> Unit>()

    fun addListener(l: (Map<String, Any?>) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (Map<String, Any?>) -> Unit) {
        listeners.remove(l)
    }

    fun emit(type: String, data: Map<String, Any?>) {
        val ev = mapOf<String, Any?>("type" to type, "data" to data)
        for (l in listeners) {
            runCatching { l(ev) }
        }
    }
}