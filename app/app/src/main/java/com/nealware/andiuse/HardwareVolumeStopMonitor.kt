package com.nealware.andiuse

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Secondary hardware-level volume stop monitor that watches system audio volume streams
 * via ContentObserver. Provides dual redundancy alongside AccessibilityService key filtering
 * so that any hardware volume rocker press reliably cancels active tasks.
 */
class HardwareVolumeStopMonitor(
    private val context: Context,
    private val onStopTriggered: () -> Unit
) : ContentObserver(Handler(Looper.getMainLooper())) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var initialMusicVolume = -1
    private var initialRingVolume = -1
    private var initialVoiceVolume = -1
    private val active = AtomicBoolean(false)

    fun start() {
        if (!active.compareAndSet(false, true)) return
        initialMusicVolume = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        initialRingVolume = audioManager?.getStreamVolume(AudioManager.STREAM_RING) ?: -1
        initialVoiceVolume = audioManager?.getStreamVolume(AudioManager.STREAM_VOICE_CALL) ?: -1
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                this
            )
        }
    }

    override fun onChange(selfChange: Boolean) {
        super.onChange(selfChange)
        if (!active.get()) return
        val currentMusic = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
        val currentRing = audioManager?.getStreamVolume(AudioManager.STREAM_RING) ?: -1
        val currentVoice = audioManager?.getStreamVolume(AudioManager.STREAM_VOICE_CALL) ?: -1

        val changed = (initialMusicVolume != -1 && currentMusic != initialMusicVolume) ||
                (initialRingVolume != -1 && currentRing != initialRingVolume) ||
                (initialVoiceVolume != -1 && currentVoice != initialVoiceVolume)

        if (changed) {
            // Restore previous volume if possible to avoid disrupting user's volume level
            if (initialMusicVolume != -1 && currentMusic != initialMusicVolume) {
                runCatching { audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, initialMusicVolume, 0) }
            }
            if (initialRingVolume != -1 && currentRing != initialRingVolume) {
                runCatching { audioManager?.setStreamVolume(AudioManager.STREAM_RING, initialRingVolume, 0) }
            }
            stop()
            onStopTriggered()
        }
    }

    fun stop() {
        if (!active.compareAndSet(true, false)) return
        runCatching {
            context.contentResolver.unregisterContentObserver(this)
        }
    }
}
