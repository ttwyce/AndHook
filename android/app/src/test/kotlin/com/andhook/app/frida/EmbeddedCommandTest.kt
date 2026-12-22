package com.andhook.app.frida

import com.andhook.app.core.frida.FridaCompat
import com.andhook.app.core.frida.RootCommands
import com.andhook.app.core.frida.ServerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class EmbeddedCommandTest {

    @Test
    fun startServerBuildsLoopbackCommandWithPidFile() {
        val cmd = RootCommands.startServer(27042)
        assertTrue(cmd.contains("cd ${RootCommands.DIR}"))
        assertTrue(cmd.contains("./${RootCommands.BIN_NAME} -l 127.0.0.1:27042"))
        assertTrue(cmd.contains("> ${RootCommands.LOG_FILE} 2>&1"))
        assertTrue(cmd.contains("echo \$! > ${RootCommands.PID_FILE}"))
        assertTrue(RootCommands.isAllowed(cmd))
    }

    @Test
    fun startServerRejectsInvalidPorts() {
        for (bad in listOf(0, -1, 65536, 100000)) {
            try {
                RootCommands.startServer(bad)
                fail("port $bad should be rejected")
            } catch (expected: IllegalArgumentException) {
                // ok
            }
        }
    }

    @Test
    fun alivenessUsesOnlyNumericPid() {
        val cmd = RootCommands.isAlive(4321)
        assertEquals("kill -0 4321", cmd)
        assertTrue(RootCommands.isAllowed(cmd))
        try {
            RootCommands.isAlive(0)
            fail("pid 0 should be rejected")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
        try {
            RootCommands.isAlive(-5)
            fail("negative pid should be rejected")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun allGeneratedCommandsPassWhitelist() {
        val commands = listOf(
            RootCommands.ensureDir(),
            RootCommands.testExecutable(),
            RootCommands.testFile(RootCommands.XZ_NAME),
            RootCommands.listDir(),
            RootCommands.copyFromCache("/data/user/0/com.andhook.app/cache/frida-server-arm64.xz", RootCommands.XZ_NAME),
            RootCommands.decompressXz(RootCommands.XZ_NAME),
            RootCommands.hasXz(),
            RootCommands.chmodExec(),
            RootCommands.startServer(27042),
            RootCommands.readPid(),
            RootCommands.isAlive(123),
            RootCommands.stopServer(),
            RootCommands.tailLog(20),
            RootCommands.forceStop("com.example.app"),
            RootCommands.launchApp("com.example.app"),
            RootCommands.readCgroupFreeze(3435),
            RootCommands.unfreezePid(3435),
            RootCommands.listProcesses(),
            RootCommands.listProcessesByName(),
            RootCommands.listProcessesDefault(),
            RootCommands.crashLogcat(),
            "id",
            "kill 123 2>/dev/null; true",
        )
        for (cmd in commands) {
            assertTrue("rejected: $cmd", RootCommands.isAllowed(cmd))
        }
    }

    @Test
    fun whitelistRejectsInjectedOrArbitraryCommands() {
        assertFalse(RootCommands.isAllowed(""))
        assertFalse(RootCommands.isAllowed("rm -rf /data/local/tmp/andhook"))
        assertFalse(RootCommands.isAllowed("id; rm -rf /"))
        assertFalse(RootCommands.isAllowed(RootCommands.ensureDir() + " ; rm -rf /data"))
        assertFalse(RootCommands.isAllowed(RootCommands.readPid() + "\nrm -rf /"))
        assertFalse(RootCommands.isAllowed("cat /data/local/tmp/andhook/server.pid`id`"))
        assertFalse(RootCommands.isAllowed("kill -0 12; reboot"))
        assertFalse(RootCommands.isAllowed(RootCommands.startServer(27042) + "; reboot"))
        assertFalse(RootCommands.isAllowed("sh -c 'reboot'"))
        assertFalse(RootCommands.isAllowed("am force-stop com.x; reboot"))
        assertFalse(RootCommands.isAllowed("ps -A -o PID,PPID,UID,ARGS; reboot"))
        assertFalse(RootCommands.isAllowed("kill -0 12345678"))
    }

    @Test
    fun fileNameAndPackageInputsAreValidated() {
        try {
            RootCommands.testFile("../etc/passwd")
            fail("path traversal should be rejected")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
        try {
            RootCommands.forceStop("com.app;reboot")
            fail("package injection should be rejected")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
        try {
            RootCommands.copyFromCache("/data/x y/z", RootCommands.XZ_NAME)
            fail("whitespace in cache path should be rejected")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun fridaMajorVersionCompatibility() {
        assertEquals(17, FridaCompat.major("17.32.1"))
        assertEquals(17, FridaCompat.major("v17.0.0"))
        assertEquals(-1, FridaCompat.major(""))
        assertTrue(FridaCompat.isCompatible("17.32.1", "17.2.0"))
        assertTrue(FridaCompat.isCompatible("17.32.1", ""))
        assertFalse(FridaCompat.isCompatible("17.32.1", "16.7.0"))
    }

    @Test
    fun serverAddressFormattingHandlesIpv6() {
        assertEquals("127.0.0.1:8848", ServerManager.addressOf("127.0.0.1", 8848))
        assertEquals("[::1]:8848", ServerManager.addressOf("::1", 8848))
        assertTrue(ServerManager.validHost("192.168.1.20"))
        assertTrue(ServerManager.validHost("frida.local"))
        assertFalse(ServerManager.validHost(""))
        assertFalse(ServerManager.validHost("host name"))
    }
}