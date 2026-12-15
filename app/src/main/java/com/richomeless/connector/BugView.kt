package com.richomeless.connector

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** A small bug that wiggles its legs and antennae every 15 seconds. */
class BugView(ctx: Context) : View(ctx) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var phase = 0f
    private val handler = Handler(Looper.getMainLooper())
    private var anim: ValueAnimator? = null
    private val tick = object : Runnable {
        override fun run() { wiggle(); handler.postDelayed(this, 15_000) }
    }

    var tint: Int = 0xFF888888.toInt()
        set(v) { field = v; invalidate() }

    fun wiggle() {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1300
            interpolator = LinearInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { phase = 0f; invalidate() }
            })
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.postDelayed(tick, 15_000)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tick)
        anim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val u = min(width, height) / 24f * 0.62f
        val ox = (width - 24 * u) / 2f
        val oy = (height - 24 * u) / 2f
        fun x(v: Float) = ox + v * u
        fun y(v: Float) = oy + v * u

        stroke.color = tint
        fill.color = tint
        stroke.strokeWidth = 1.7f * u

        val env = sin(PI * phase).toFloat()
        val w = env * sin(phase * 2f * PI.toFloat() * 4f)   // -1..1 oscillation

        fun limb(ax: Float, ay: Float, ex: Float, ey: Float, deg: Float) {
            c.save()
            c.rotate(deg, x(ax), y(ay))
            c.drawLine(x(ax), y(ay), x(ex), y(ey), stroke)
            c.restore()
        }

        // legs: tripod gait (alternating sides and rows)
        val ay = floatArrayOf(10.8f, 14.4f, 18.0f)
        val ey = floatArrayOf(8.8f, 14.4f, 20.0f)
        val ex = floatArrayOf(3.2f, 2.4f, 3.3f)
        for (i in 0 until 3) {
            val s = if (i % 2 == 0) 1f else -1f
            limb(7.8f, ay[i], ex[i], ey[i], 24f * w * s)
            limb(24f - 7.8f, ay[i], 24f - ex[i], ey[i], -24f * w * s)
        }
        // antennae
        limb(10.7f, 4.5f, 8.4f, 1.6f, 30f * w)
        limb(13.3f, 4.5f, 15.6f, 1.6f, -30f * w)

        // head and body
        c.drawCircle(x(12f), y(5.9f), 2.5f * u, fill)
        rect.set(x(7.4f), y(8.6f), x(16.6f), y(20.6f))
        c.drawOval(rect, fill)
    }
}
