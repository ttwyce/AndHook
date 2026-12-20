package com.andhook.app

import com.andhook.app.core.frida.SuManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootStatusTest {
    @Test
    fun parsesRootUidFromSuIdOutput() {
        assertTrue(SuManager.hasRootUid("uid=0(root) gid=0(root) groups=0(root)"))
        assertTrue(SuManager.hasRootUid("uid=0(root) gid=2000(shell)"))
        assertFalse(SuManager.hasRootUid("uid=2000(shell) gid=2000(shell)"))
        assertFalse(SuManager.hasRootUid("uid=10000(u0_a0)"))
        assertFalse(SuManager.hasRootUid(""))
    }

    @Test
    fun detectsRootManagerFromSuVersionOutput() {
        assertEquals("Magisk", SuManager.managerFromVersion("27.0:MAGISKSU"))
        assertEquals("Magisk", SuManager.managerFromVersion("MAGISK (27000)"))
        assertEquals("KernelSU", SuManager.managerFromVersion("KernelSU 1.0.0"))
        assertEquals("APatch", SuManager.managerFromVersion("APatch 0.10"))
        assertEquals("su", SuManager.managerFromVersion("unknown su build"))
        assertEquals("", SuManager.managerFromVersion(""))
    }
}
