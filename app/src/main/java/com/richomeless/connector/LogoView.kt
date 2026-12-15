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

/**
 * Hand-drawn monoline "Connector" wordmark (its own letterforms, not a system font).
 * The animation is the widget logo animation, exactly: a white pulse trims along
 * each letter in turn (same keyframes as widget_logo_avd.xml), and the status
 * dot beats with an expanding ring. The widget loop is 4200 ms; this runs 15%
 * faster, so one loop is 4200 / 1.15 = 3652 ms.
 * Driven by the wall clock, not a ValueAnimator, so the Developer options
 * animator-duration scale cannot change its speed.
 */
class LogoView(ctx: Context) : View(ctx) {

    var colorA: Int = 0xFFE57373.toInt()
        set(v) { field = v; shader = null; invalidate() }
    var colorB: Int = 0xFFFFB74D.toInt()
        set(v) { field = v; shader = null; invalidate() }
    var pulseColor: Int = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidate() }

    private val letters = ArrayList<Path>()
    private val letterContours = ArrayList<List<Float>>()
    private val letterTotals = ArrayList<Float>()
    private val seg = Path()
    private var wordWidth = 0f

    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 2.5f
    }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 3.1f
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
    private var shader: Shader? = null
    private var t = 0f
    private var startMs = 0L

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            t = ((SystemClock.uptimeMillis() - startMs) % 3652L) / 3652f
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    // Widget keyframes per letter: trimPathEnd rises 0 -> 1 between
    // [endFrom, endTo], trimPathStart rises 0 -> 1 between [startFrom, startTo].
    private val endFrom = floatArrayOf(0.04f, 0.12f, 0.21f, 0.29f, 0.38f, 0.47f, 0.55f, 0.64f, 0.72f)
    private val endTo = floatArrayOf(0.18f, 0.27f, 0.35f, 0.43f, 0.52f, 0.60f, 0.69f, 0.78f, 0.86f)
    private val startFrom = floatArrayOf(0.10f, 0.18f, 0.27f, 0.35f, 0.44f, 0.53f, 0.61f, 0.70f, 0.78f)
    private val startTo = floatArrayOf(0.24f, 0.33f, 0.41f, 0.49f, 0.58f, 0.67f, 0.75f, 0.84f, 0.92f)

    private val unit get() = resources.displayMetrics.density * 1.3f
    private val pad get() = resources.displayMetrics.density * 6f

    init { build() }

    private fun build() {
        var x = 0f
        val gap = 5.5f
        fun letter(w: Float, draw: (Path, Float) -> Unit) {
            val p = Path()
            draw(p, x)
            letters.add(p)
            val lens = ArrayList<Float>()
            var total = 0f
            val pm = PathMeasure(p, false)
            do { val l = pm.length; lens.add(l); total += l } while (pm.nextContour())
            letterContours.add(lens)
            letterTotals.add(total)
            x += w + gap
        }
        letter(16f) { p, ox -> p.arcTo(RectF(ox, 0f, ox + 16f, 20f), -40f, -280f, true) }
        letter(13f) { p, ox -> p.addOval(RectF(ox, 7f, ox + 13f, 20f), Path.Direction.CW) }
        repeat(2) {
            letter(12f) { p, ox ->
                p.moveTo(ox, 20f); p.lineTo(ox, 7f)
                p.moveTo(ox, 12.5f)
                p.cubicTo(ox + 0.5f, 8.5f, ox + 3.5f, 7f, ox + 6.5f, 7f)
                p.cubicTo(ox + 10f, 7f, ox + 12f, 9f, ox + 12f, 13f)
                p.lineTo(ox + 12f, 20f)
            }
        }
        letter(13f) { p, ox ->
            p.moveTo(ox, 13.5f); p.lineTo(ox + 13f, 13.5f)
            p.arcTo(RectF(ox, 7f, ox + 13f, 20f), 0f, -320f, false)
        }
        letter(13f) { p, ox -> p.arcTo(RectF(ox, 7f, ox + 13f, 20f), -40f, -280f, true) }
        letter(9f) { p, ox ->
            p.moveTo(ox + 4.5f, 2f); p.lineTo(ox + 4.5f, 16.5f)
            p.quadTo(ox + 4.5f, 20f, ox + 8.5f, 20f)
            p.moveTo(ox, 7f); p.lineTo(ox + 9f, 7f)
        }
        letter(13f) { p, ox -> p.addOval(RectF(ox, 7f, ox + 13f, 20f), Path.Direction.CW) }
        letter(8f) { p, ox ->
            p.moveTo(ox, 20f); p.lineTo(ox, 7f)
            p.moveTo(ox, 13f)
            p.cubicTo(ox + 1f, 8.5f, ox + 3.5f, 7f, ox + 7.5f, 7f)
        }
        wordWidth = x - gap
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val u = unit
        setMeasuredDimension(
            ((wordWidth + 12f) * u + 2 * pad).toInt(),
            // Letters are 20 units tall, but the dot's ring reaches
            // 18.5 + ~8 = 26.5 units down; 23 + pad keeps it unclipped.
            (23f * u + 2 * pad).toInt()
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

    private fun ramp(from: Float, to: Float): Float =
        ((t - from) / (to - from)).coerceIn(0f, 1f)

    override fun onDraw(c: Canvas) {
        val u = unit
        c.save()
        c.translate(pad, pad)
        c.scale(u, u)

        if (shader == null) shader = LinearGradient(0f, 0f, wordWidth, 0f, colorA, colorB, Shader.TileMode.CLAMP)
        base.shader = shader
        for (p in letters) c.drawPath(p, base)

        // White pulse trimming along each letter, exactly like the widget.
        core.color = pulseColor
        for (i in letters.indices) {
            val start = ramp(startFrom[i], startTo[i]) * letterTotals[i]
            val end = ramp(endFrom[i], endTo[i]) * letterTotals[i]
            if (end <= start) continue
            val pm = PathMeasure(letters[i], false)
            var offset = 0f
            for (len in letterContours[i]) {
                val s = (start - offset).coerceIn(0f, len)
                val e = (end - offset).coerceIn(0f, len)
                if (e > s) {
                    seg.reset()
                    pm.getSegment(s, e, seg, true)
                    c.drawPath(seg, core)
                }
                offset += len
                if (!pm.nextContour()) break
            }
        }

        // Heartbeat dot and ring, exactly like the widget (1400 ms there,
        // scaled with the rest of the loop here).
        val beat = (t * 3f) % 1f
        val dx = wordWidth + 5f
        val dy = 18.5f
        val ringScale = 0.3f + 2.9f * (1f - (1f - beat) * (1f - beat))
        ring.color = (colorB and 0x00FFFFFF) or (((1f - beat) * 0.7f * 255).toInt() shl 24)
        ring.strokeWidth = 1.2f * ringScale
        c.drawCircle(dx, dy, 1.9f * ringScale, ring)
        val dotScale = when {
            beat < 0.2f -> 1f + 0.35f * (beat / 0.2f)
            beat < 0.5f -> 1.35f - 0.35f * ((beat - 0.2f) / 0.3f)
            else -> 1f
        }
        dot.color = colorB
        c.drawCircle(dx, dy, 1.9f * dotScale, dot)

        c.restore()
    }
}
