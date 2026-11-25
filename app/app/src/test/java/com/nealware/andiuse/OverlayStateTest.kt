package com.nealware.andiuse

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OverlayStateTest {
    @Test fun progressKeepsIndicatorVisibleUntilTerminalStop() {
        val state = OverlayState()
        state.start("task", "Reading")
        repeat(100) { state.update("task", "Action $it"); assertTrue(state.snapshot().visible) }
        state.stop("task")
        state.update("task", "Late response")
        assertFalse(state.snapshot().visible)
    }
    @Test fun staleUpdatesAndStopsDoNotAffectNewTask() {
        val state = OverlayState()
        state.start("old", "Old"); state.stop("old"); state.start("new", "Current")
        state.update("old", "Late response")
        assertFalse(state.stop("old"))
        assertEquals("new", state.snapshot().taskId)
        assertEquals("Current", state.snapshot().status)
        assertTrue(state.snapshot().visible)
    }
    @Test fun hardwareThreadInvalidatesBeforeUiCleanup() {
        val state = OverlayState()
        state.start("task", "Reading")
        val stopped = CountDownLatch(1)
        Thread { state.stop("task"); stopped.countDown() }.apply { isDaemon = true; start() }
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        assertNull(state.snapshot().taskId)
        assertFalse(state.snapshot().visible)
    }
}
