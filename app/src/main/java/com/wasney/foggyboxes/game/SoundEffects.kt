package com.wasney.foggyboxes.game

import android.media.AudioManager
import android.media.ToneGenerator

class SoundEffects {

    private var toneGenerator: ToneGenerator? = null

    private fun getToneGenerator(): ToneGenerator? {
        if (toneGenerator == null) {
            toneGenerator = try {
                ToneGenerator(AudioManager.STREAM_MUSIC, 45)
            } catch (_: Throwable) {
                null
            }
        }
        return toneGenerator
    }

    fun playLineWipe(enabled: Boolean) {
        if (!enabled) return
        try {
            getToneGenerator()?.startTone(ToneGenerator.TONE_PROP_BEEP, 45)
        } catch (_: Throwable) {
        }
    }

    fun playBoxClaimed(enabled: Boolean, isBonus: Boolean) {
        if (!enabled) return
        try {
            val tone = if (isBonus) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP2
            getToneGenerator()?.startTone(tone, if (isBonus) 130 else 80)
        } catch (_: Throwable) {
        }
    }

    fun playGameOver(enabled: Boolean) {
        if (!enabled) return
        try {
            getToneGenerator()?.startTone(ToneGenerator.TONE_PROP_PROMPT, 240)
        } catch (_: Throwable) {
        }
    }

    fun release() {
        try {
            toneGenerator?.release()
        } catch (_: Throwable) {
        }
        toneGenerator = null
    }
}
