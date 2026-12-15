package com.richomeless.connector

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** A small bug with short curved legs; it wiggles its legs and antennae every 15 seconds. */
class BugView(ctx: Context) : View(ctx) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val limb = Path()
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
        stroke.strokeWidth = 1.5f * u

        val env = sin(PI * phase).toFloat()
        val w = env * sin(phase * 2f * PI.toFloat() * 4f)   // -1..1 oscillation

        // one short curved limb: start (ax, ay) -> control (cx, cy) -> end (ex, ey), rotated around its start
        fun curve(ax: Float, ay: Float, cx: Float, cy: Float, ex: Float, ey: Float, deg: Float) {
            limb.reset()
            limb.moveTo(x(ax), y(ay))
            limb.quadTo(x(cx), y(cy), x(ex), y(ey))
            c.save()
            c.rotate(deg, x(ax), y(ay))
            c.drawPath(limb, stroke)
            c.restore()
        }

        // legs: short, curved, tripod gait
        val s0 = 1f; val s1 = -1f
        curve(8.0f, 10.8f, 5.6f, 9.4f, 4.2f, 11.0f, 16f * w * s0)
        curve(7.6f, 14.2f, 4.8f, 13.6f, 3.8f, 15.4f, 16f * w * s1)
        curve(8.0f, 17.6f, 5.6f, 18.2f, 4.6f, 20.0f, 16f * w * s0)
        curve(16.0f, 10.8f, 18.4f, 9.4f, 19.8f, 11.0f, -16f * w * s0)
        curve(16.4f, 14.2f, 19.2f, 13.6f, 20.2f, 15.4f, -16f * w * s1)
        curve(16.0f, 17.6f, 18.4f, 18.2f, 19.4f, 20.0f, -16f * w * s0)

        // short curved antennae
        curve(11.2f, 4.6f, 10.4f, 3.0f, 9.2f, 2.7f, 22f * w)
        curve(12.8f, 4.6f, 13.6f, 3.0f, 14.8f, 2.7f, -22f * w)

        // head and body
        c.drawCircle(x(12f), y(6.2f), 2.3f * u, fill)
        rect.set(x(7.6f), y(8.9f), x(16.4f), y(20.4f))
        c.drawOval(rect, fill)
    }
}
