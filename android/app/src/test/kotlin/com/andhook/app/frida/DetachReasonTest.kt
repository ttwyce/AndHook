package com.andhook.app.frida

import com.andhook.app.core.frida.RuntimeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetachReasonTest {

    @Test
    fun fridaDetachReasonEnumMatchesFridaCore() {
        assertEquals("application_requested", RuntimeManager.detachReasonName(1))
        assertEquals("process_replaced", RuntimeManager.detachReasonName(2))
        assertEquals("process_terminated", RuntimeManager.detachReasonName(3))
        assertEquals("connection_terminated", RuntimeManager.detachReasonName(4))
        assertEquals("device_lost", RuntimeManager.detachReasonName(5))
        assertEquals("unknown(9)", RuntimeManager.detachReasonName(9))
    }

    @Test
    fun sessionDeadErrorsAreRecognized() {
        assertTrue(RuntimeManager.isSessionDeadError("The connection is closed"))
        assertTrue(RuntimeManager.isSessionDeadError("session is detached"))
        assertTrue(RuntimeManager.isSessionDeadError("session not found: 17"))
        assertTrue(RuntimeManager.isSessionDeadError("device lost"))
        assertFalse(RuntimeManager.isSessionDeadError("script load timed out after 5s"))
        assertFalse(RuntimeManager.isSessionDeadError("SyntaxError: unexpected token"))
    }

    @Test
    fun crashIsProcessTerminatedWithCrashSummary() {
        assertTrue(RuntimeManager.isCrashDetach(3, "SIGSEGV"))
        assertFalse(RuntimeManager.isCrashDetach(3, ""))
        // 4 is CONNECTION_TERMINATED, not a crash, even if some summary were present.
        assertFalse(RuntimeManager.isCrashDetach(4, "x"))
        assertFalse(RuntimeManager.isCrashDetach(1, "user requested"))
        assertFalse(RuntimeManager.isCrashDetach(5, ""))
    }
}
