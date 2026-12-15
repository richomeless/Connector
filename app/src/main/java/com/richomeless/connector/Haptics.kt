package com.richomeless.connector

import android.content.Context
import android.os.VibrationEffect
import android.os.VibratorManager

object Haptics {
    private fun vib(ctx: Context, e: VibrationEffect) {
        try { ctx.getSystemService(VibratorManager::class.java).defaultVibrator.vibrate(e) } catch (_: Throwable) {}
    }

    /** Short double-tap shake on success, one heavy click on failure. */
    fun done(ctx: Context, ok: Boolean) {
        vib(
            ctx,
            if (ok) VibrationEffect.createWaveform(longArrayOf(0, 22, 60, 34), intArrayOf(0, 150, 0, 230), -1)
            else VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        )
    }

    /** A crisp blip, for the folder toggle. */
    fun blip(ctx: Context) = vib(ctx, VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))

    /** A light tick, for the counter buttons. */
    fun tick(ctx: Context) = vib(ctx, VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
}
