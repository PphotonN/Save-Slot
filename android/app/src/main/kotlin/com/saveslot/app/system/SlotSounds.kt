package com.saveslot.app.system

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import com.saveslot.app.R

/**
 * The slot's mechanical sounds: the cartridge sliding down its guides, the latch seating, and the
 * spring kicking it back out. Short, quiet, and played through the sonification stream.
 *
 * Silent and vibrate modes are respected: a phone set to be quiet gets the haptics alone.
 */
class SlotSounds(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)

    private val pool = SoundPool.Builder()
        .setMaxStreams(3)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()

    private val slide = pool.load(context, R.raw.slot_slide, 1)
    private val latch = pool.load(context, R.raw.slot_latch, 1)
    private val eject = pool.load(context, R.raw.slot_eject, 1)

    fun slide(enabled: Boolean) = play(slide, enabled, volume = 0.55f)

    fun latch(enabled: Boolean) = play(latch, enabled, volume = 0.8f)

    fun eject(enabled: Boolean) = play(eject, enabled, volume = 0.7f)

    private fun play(soundId: Int, enabled: Boolean, volume: Float) {
        if (!enabled || soundId == 0) return
        if (audioManager?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        pool.play(soundId, volume, volume, 1, 0, 1f)
    }
}
