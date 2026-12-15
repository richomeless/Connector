package com.richomeless.connector

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/**
 * Hand-drawn monoline "Connector" wordmark (its own letterforms, not a system font).
 * Life signs: a light pulse travels along the strokes, the stroke breathes, and a status dot beats at the end.
 */
class LogoView(ctx: Context) : View(ctx) {

    var colorA: Int = 0xFFE57373.toInt()
        set(v) { field = v; shader = null; invalidate() }
    var colorB: Int = 0xFFFFB74D.toInt()
        set(v) { field = v; shader = null; invalidate() }
    var pulseColor: Int = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidate() }

    private val path = Path()
    private val seg = Path()
    private val contourLen = ArrayList<Float>()
    private var total = 0f
    private var wordWidth = 0f

    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 2.5f
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 5.2f
    }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 3.1f
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
    private var shader: Shader? = null
    private var t = 0f
    private var startMs = 0L

    // Driven by the wall clock, not a ValueAnimator, so the Developer options
    // animator-duration scale cannot speed it up: one loop is always the same
    // 4200 ms as the widget logo animation.
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            t = ((SystemClock.uptimeMillis() - startMs) % 4200L) / 4200f
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val unit get() = resources.displayMetrics.density * 1.3f
    private val pad get() = resources.displayMetrics.density * 6f

    init { build() }

    private fun build() {
        var x = 0f
        val gap = 5.5f
        fun bigC(ox: Float) { path.arcTo(RectF(ox, 0f, ox + 16f, 20f), -40f, -280f, true) }
        fun smallC(ox: Float) { path.arcTo(RectF(ox, 7f, ox + 13f, 20f), -40f, -280f, true) }
        fun o(ox: Float) { path.addOval(RectF(ox, 7f, ox + 13f, 20f), Path.Direction.CW) }
        fun n(ox: Float) {
            path.moveTo(ox, 20f); path.lineTo(ox, 7f)
            path.moveTo(ox, 12.5f)
            path.cubicTo(ox + 0.5f, 8.5f, ox + 3.5f, 7f, ox + 6.5f, 7f)
            path.cubicTo(ox + 10f, 7f, ox + 12f, 9f, ox + 12f, 13f)
            path.lineTo(ox + 12f, 20f)
        }
        fun e(ox: Float) {
            path.moveTo(ox, 13.5f); path.lineTo(ox + 13f, 13.5f)
            path.arcTo(RectF(ox, 7f, ox + 13f, 20f), 0f, -320f, false)
        }
        fun tt(ox: Float) {
            path.moveTo(ox + 4.5f, 2f); path.lineTo(ox + 4.5f, 16.5f)
            path.quadTo(ox + 4.5f, 20f, ox + 8.5f, 20f)
            path.moveTo(ox, 7f); path.lineTo(ox + 9f, 7f)
        }
        fun r(ox: Float) {
            path.moveTo(ox, 20f); path.lineTo(ox, 7f)
            path.moveTo(ox, 13f)
            path.cubicTo(ox + 1f, 8.5f, ox + 3.5f, 7f, ox + 7.5f, 7f)
        }
        bigC(x); x += 16f + gap
        o(x); x += 13f + gap
        n(x); x += 12f + gap
        n(x); x += 12f + gap
        e(x); x += 13f + gap
        smallC(x); x += 13f + gap
        tt(x); x += 9f + gap
        o(x); x += 13f + gap
        r(x); x += 8f
        wordWidth = x

        val pm = PathMeasure(path, false)
        total = 0f
        do { val l = pm.length; contourLen.add(l); total += l } while (pm.nextContour())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val u = unit
        setMeasuredDimension(
            ((wordWidth + 12f) * u + 2 * pad).toInt(),
            (20f * u + 2 * pad).toInt()
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startMs = SystemClock.uptimeMillis()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val u = unit
        c.save()
        c.translate(pad, pad)
        c.scale(u, u)

        if (shader == null) shader = LinearGradient(0f, 0f, wordWidth, 0f, colorA, colorB, Shader.TileMode.CLAMP)
        base.shader = shader
        base.alpha = (215 + 40 * sin(t * 2f * PI.toFloat())).toInt().coerceIn(0, 255)   // breathing
        c.drawPath(path, base)

        // traveling pulse along the strokes
        val pos = t * total
        val tail = 16f
        val pm = PathMeasure(path, false)
        var start = 0f
        var idx = 0
        while (true) {
            val len = contourLen[idx]
            if (pos <= start + len) {
                val local = pos - start
                seg.reset()
                pm.getSegment((local - tail).coerceAtLeast(0f), local, seg, true)
                glow.color = (pulseColor and 0x00FFFFFF) or 0x55000000
                core.color = pulseColor
                c.drawPath(seg, glow)
                c.drawPath(seg, core)
                break
            }
            start += len
            idx++
            if (idx >= contourLen.size || !pm.nextContour()) break
        }

        // heartbeat dot after the word
        val beat = (t * 3f) % 1f
        val dx = wordWidth + 5f
        val dy = 18.5f
        dot.color = colorB
        c.drawCircle(dx, dy, 1.9f + 0.5f * sin(beat * PI.toFloat()), dot)
        ring.color = (colorB and 0x00FFFFFF) or (((1f - beat) * 150).toInt() shl 24)
        c.drawCircle(dx, dy, 1.9f + 5f * beat, ring)

        c.restore()
    }
}
