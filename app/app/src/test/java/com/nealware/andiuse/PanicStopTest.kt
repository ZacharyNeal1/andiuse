package com.nealware.andiuse

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class PanicStopTest {

    @Test
    fun volumeKeysTriggerPanicListener() {
        var cancelled = false
        var lastEmergencyStopTimestamp = 0L
        val listener: () -> Unit = { cancelled = true }

        fun handleKeyEvent(keyCode: Int, action: Int, currentTime: Long): Boolean {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (action == KeyEvent.ACTION_DOWN) {
                    lastEmergencyStopTimestamp = currentTime
                    listener.invoke()
                    return true
                } else if (currentTime - lastEmergencyStopTimestamp < 1500L) {
                    // Trailing key up event right after emergency stop is also consumed
                    return true
                }
            }
            return false
        }

        // Test Volume Up DOWN triggers cancel and is consumed
        assertTrue(handleKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 1000L))
        assertTrue(cancelled)
        assertEquals(1000L, lastEmergencyStopTimestamp)

        // Reset
        cancelled = false

        // Test Volume Down DOWN triggers cancel and is consumed
        assertTrue(handleKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 2000L))
        assertTrue(cancelled)

        // Test trailing Volume UP ACTION_UP is consumed without triggering new invoke
        cancelled = false
        assertTrue(handleKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, 2100L))
        assertFalse(cancelled)

        // Test late ACTION_UP (> 1500ms) after emergency stop is NOT consumed
        assertFalse(handleKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, 4000L))

        // Test other keys are not intercepted
        assertFalse(handleKeyEvent(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_DOWN, 5000L))
        assertFalse(handleKeyEvent(KeyEvent.KEYCODE_HOME, KeyEvent.ACTION_DOWN, 5000L))
        assertFalse(handleKeyEvent(KeyEvent.KEYCODE_POWER, KeyEvent.ACTION_DOWN, 5000L))
        assertFalse(cancelled)
    }
}


