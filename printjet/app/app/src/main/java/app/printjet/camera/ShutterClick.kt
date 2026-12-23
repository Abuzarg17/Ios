package app.printjet.camera

import android.content.Context
import android.media.AudioManager
import android.media.MediaActionSound
import android.os.Build

/**
 * The phone's own camera click, as loud as its other system sounds. A phone on silent, or one
 * that only vibrates, doesn't click, except in the countries whose law wants it.
 */
class ShutterClick(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    // Read beforehand, so that it comes with the photo.
    private val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }

    fun play() {
        val must = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && MediaActionSound.mustPlayShutterSound()
        if (must || audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) sound.play(MediaActionSound.SHUTTER_CLICK)
    }

    fun close() = sound.release()
}
