package com.andhook.app

import com.andhook.app.core.FacadeLanes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FacadeLanesTest {
    @Test
    fun readCallCompletesWhileWriteLaneIsBlocked() {
        val lanes = FacadeLanes(
            writeExecutor = Executors.newSingleThreadExecutor(),
            readExecutor = Executors.newFixedThreadPool(2),
            iconExecutor = Executors.newSingleThreadExecutor(),
        )
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val caller = Executors.newSingleThreadExecutor()
        try {
            val writeFuture = caller.submit<Any?> {
                lanes.submit("appSetEnabled", 5) {
                    writeEntered.countDown()
                    releaseWrite.await(5, TimeUnit.SECONDS)
                    "write-done"
                }
            }
            assertTrue("write lane should start", writeEntered.await(2, TimeUnit.SECONDS))

            // A read request must not queue behind the blocked write operation.
            val readResult = lanes.submit("getStatus", 2) { "read-ok" }
            assertEquals("read-ok", readResult)

            releaseWrite.countDown()
            assertEquals("write-done", writeFuture.get(2, TimeUnit.SECONDS))
        } finally {
            releaseWrite.countDown()
            caller.shutdownNow()
            lanes.shutdownNow()
        }
    }

    @Test
    fun iconLaneIsIsolatedFromReadLane() {
        val lanes = FacadeLanes(
            writeExecutor = Executors.newSingleThreadExecutor(),
            readExecutor = Executors.newFixedThreadPool(2),
            iconExecutor = Executors.newSingleThreadExecutor(),
        )
        val iconEntered = CountDownLatch(1)
        val releaseIcon = CountDownLatch(1)
        val caller = Executors.newSingleThreadExecutor()
        try {
            val iconFuture = caller.submit<Any?> {
                lanes.submit("appIcons", 5) {
                    iconEntered.countDown()
                    releaseIcon.await(5, TimeUnit.SECONDS)
                    "icons-done"
                }
            }
            assertTrue(iconEntered.await(2, TimeUnit.SECONDS))
            assertEquals("app-ok", lanes.submit("appList", 2) { "app-ok" })
            releaseIcon.countDown()
            assertEquals("icons-done", iconFuture.get(2, TimeUnit.SECONDS))
        } finally {
            releaseIcon.countDown()
            caller.shutdownNow()
            lanes.shutdownNow()
        }
    }

    @Test
    fun routesReadsIconsAndWritesToExpectedLanes() {
        val lanes = FacadeLanes(
            writeExecutor = Executors.newSingleThreadExecutor(),
            readExecutor = Executors.newSingleThreadExecutor(),
            iconExecutor = Executors.newSingleThreadExecutor(),
        )
        try {
            assertTrue(lanes.isReadMethod("appList"))
            assertTrue(lanes.isReadMethod("appGet"))
            assertTrue(lanes.isReadMethod("listScripts"))
            assertTrue(lanes.isReadMethod("recordList"))
            assertTrue(lanes.isReadMethod("logList"))
            assertTrue(lanes.isIconMethod("appIcons"))
            assertFalse(lanes.isReadMethod("appSetEnabled"))
            assertFalse(lanes.isIconMethod("appGet"))
            assertFalse(lanes.isReadMethod("hookToggle"))
        } finally {
            lanes.shutdownNow()
        }
    }
}