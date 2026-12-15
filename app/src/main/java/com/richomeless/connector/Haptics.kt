package com.richomeless.connector

import android.content.Context
import android.os.VibrationEffect
import android.os.VibratorManager

object Haptics {
    /** Short double-tap shake on success, one heavy click on failure. */
    fun done(ctx: Context, ok: Boolean) {
        try {
            val v = ctx.getSystemService(VibratorManager::class.java).defaultVibrator
            val effect = if (ok)
                VibrationEffect.createWaveform(longArrayOf(0, 22, 60, 34), intArrayOf(0, 150, 0, 230), -1)
            else
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            v.vibrate(effect)
        } catch (_: Throwable) {}
    }
}
