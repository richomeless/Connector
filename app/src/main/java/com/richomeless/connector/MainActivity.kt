package com.richomeless.connector

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.math.abs
import kotlin.math.exp

/**
 * Types colored lines into [tv] character by character (one batch per display frame) while
 * [box] smoothly unfolds to the text height, so the result list drops open instead of jumping.
 */
class Typer(private val tv: TextView, private val box: View) : Choreographer.FrameCallback {
    private class Line(val text: String, val color: Int?)

    private val queue = java.util.ArrayDeque<Line>()
    private val sb = SpannableStringBuilder()
    private var cur: Line? = null
    private var pos = 0
    private var curStart = 0
    private var span: ForegroundColorSpan? = null
    private var running = false
    private var lastNs = 0L
    private var h = -1f

    fun reset() {
        queue.clear(); sb.clear(); sb.clearSpans()
        cur = null; pos = 0; span = null
        start()
    }

    fun enqueue(text: String, color: Int? = null) {
        queue.add(Line(text, color))
        start()
    }

    private fun start() {
        if (!running) {
            running = true
            lastNs = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        val dt = if (lastNs == 0L) 1f / 60f else ((frameTimeNanos - lastNs) / 1e9f).coerceAtMost(0.05f)
        lastNs = frameTimeNanos

        // 1) typing: speed grows with the backlog so long output never lags behind
        var backlog = 0
        for (l in queue) backlog += l.text.length
        cur?.let { backlog += it.text.length - pos }
        var n = (2 + backlog / 30).coerceAtMost(48)
        while (n > 0) {
            if (cur == null) {
                val l = queue.poll() ?: break
                cur = l; pos = 0; curStart = sb.length
                span = l.color?.let { ForegroundColorSpan(it) }
            }
            val c = cur!!
            sb.append(c.text[pos]); pos++; n--
            span?.let { sb.setSpan(it, curStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            if (pos >= c.text.length) { sb.append('\n'); cur = null; span = null }
        }
        if (sb.length > 6000) {
            sb.delete(0, 2000)
            curStart = (curStart - 2000).coerceAtLeast(0)
        }
        val typing = cur != null || queue.isNotEmpty()
        val shown = SpannableStringBuilder(sb)
        if (typing) shown.append("\u258C")
        else if (shown.isNotEmpty() && shown[shown.length - 1] == '\n') shown.delete(shown.length - 1, shown.length)
        tv.text = shown

        // 2) unfold: ease the container height toward the text height (frame-rate independent)
        var animating = false
        val w = box.width
        if (w > 0) {
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val target = tv.measuredHeight.toFloat()
            if (h < 0f) h = box.height.toFloat()
            h += (target - h) * (1f - exp(-dt * 14f))
            if (abs(target - h) < 0.5f) h = target
            animating = abs(target - h) > 0.5f
            val lp = box.layoutParams
            if (animating || typing) {
                lp.height = h.toInt()
            } else {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                h = -1f
            }
            box.layoutParams = lp
        }

        if (typing || animating) Choreographer.getInstance().postFrameCallback(this) else running = false
    }
}

class MainActivity : Activity() {

    private val night get() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // Material You palette from the system's dynamic colors
    private val bg get() = getColor(if (night) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_10)
    private val cCard get() = getColor(if (night) android.R.color.system_neutral2_800 else android.R.color.system_accent2_100)
    private val cText get() = getColor(if (night) android.R.color.system_neutral1_100 else android.R.color.system_neutral1_900)
    private val cSub get() = getColor(if (night) android.R.color.system_neutral2_300 else android.R.color.system_neutral2_700)
    private val primary get() = getColor(if (night) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
    private val onPrimary get() = getColor(if (night) android.R.color.system_accent1_900 else android.R.color.system_accent1_0)
    private val tonal get() = getColor(if (night) android.R.color.system_accent2_700 else android.R.color.system_accent2_200)
    private val onTonal get() = getColor(if (night) android.R.color.system_accent2_100 else android.R.color.system_accent2_900)
    private val c0 get() = if (night) 0xFF4DD0E1.toInt() else 0xFF00838F.toInt()      // profile 0: teal
    private val c10 get() = if (night) 0xFFCE93D8.toInt() else 0xFF7B1FA2.toInt()     // profile 10: violet
    private val amber get() = if (night) 0xFFFFC857.toInt() else 0xFFB26A00.toInt()   // file name
    private val green get() = if (night) 0xFF4ADE80.toInt() else 0xFF1E8E3E.toInt()
    private val red get() = if (night) 0xFFF2564B.toInt() else 0xFFC62828.toInt()

    private lateinit var statusText: TextView
    private lateinit var grantBtn: Button
    private lateinit var resultText: TextView
    private lateinit var typer: Typer
    private lateinit var scroll: ScrollView
    private var barsHidden = false
    private var busy = false

    private val permListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(bg)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        window.insetsController?.systemBarsBehavior =
            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(root)
            // Padding uses the insets as if the bars were visible, so hiding the status bar never shifts the layout.
            setOnApplyWindowInsetsListener { _, insets ->
                val b = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                root.setPadding(dp(20) + b.left, dp(28) + b.top, dp(20) + b.right, dp(24) + b.bottom)
                insets
            }
            // Hide the status bar (clock, notification and network icons) while content scrolls under it.
            setOnScrollChangeListener { _, _, y, _, _ ->
                val wantHidden = y > dp(20)
                if (wantHidden != barsHidden) {
                    barsHidden = wantHidden
                    val c = window.insetsController
                    if (wantHidden) c?.hide(WindowInsets.Type.statusBars())
                    else c?.show(WindowInsets.Type.statusBars())
                }
            }
        }

        root.addView(LogoView(this).apply {
            colorA = if (night) getColor(android.R.color.system_accent1_300) else getColor(android.R.color.system_accent1_600)
            colorB = if (night) getColor(android.R.color.system_accent3_300) else getColor(android.R.color.system_accent3_600)
            pulseColor = if (night) 0xFFFFFFFF.toInt() else 0xFF1B1B1F.toInt()
            contentDescription = "Connector"
        })
        root.addView(TextView(this).apply {
            val s0 = Bridge.meStorage
            val s1 = Bridge.otherStorage
            val sp = SpannableString("$s0  \u2194  $s1")
            sp.setSpan(ForegroundColorSpan(colorOf(s0)), 0, s0.length, 0)
            sp.setSpan(ForegroundColorSpan(cSub), s0.length, s0.length + 5, 0)
            sp.setSpan(ForegroundColorSpan(colorOf(s1)), s0.length + 5, sp.length, 0)
            this.text = sp
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(4), 0, dp(20))
        })

        // Status card
        val statusCard = card()
        statusText = TextView(this).apply { textSize = 17f; setTextColor(cText) }
        grantBtn = button("Grant Shizuku access", tonal, onTonal) {
            try { Shizuku.requestPermission(1) } catch (_: Throwable) {}
        }
        statusCard.addView(statusText)
        statusCard.addView(grantBtn)
        root.addView(statusCard)

        // Actions
        root.addView(button("From ${Bridge.otherName}", primary, onPrimary) {
            runAction("From ${Bridge.otherName}") { Bridge.pull(it) }
        }.also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) })
        root.addView(button("To ${Bridge.otherName}", tonal, onTonal) {
            runAction("To ${Bridge.otherName}") { Bridge.pushNewest(it) }
        })

        // Transfer folder selector
        root.addView(TextView(this).apply {
            this.text = "Transfer folder"
            textSize = 13f
            setTextColor(cSub)
            setPadding(dp(4), dp(16), 0, dp(6))
        })
        root.addView(folderRow())

        // Live result: typewriter text inside a box that unfolds smoothly
        val resCard = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
        resCard.addView(TextView(this).apply {
            this.text = "Result"
            textSize = 15f
            setTextColor(cText)
        })
        resultText = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(cSub)
            setPadding(0, dp(8), 0, 0)
            layoutParams = FrameLayout.LayoutParams(-1, -2)
        }
        val box = FrameLayout(this).apply {
            clipChildren = true
            addView(resultText)
        }
        resCard.addView(box)
        root.addView(resCard)
        typer = Typer(resultText, box)
        resultText.text = Bridge.lastResult(this).ifEmpty { "Nothing yet" }

        // How it works
        val howCard = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
        howCard.addView(TextView(this).apply {
            this.text = "How it works"
            textSize = 15f
            setTextColor(cText)
        })
        howCard.addView(TextView(this).apply {
            this.text = "To: share any file to Connector, or tap \"To\" to move the newest file in Download.\n\nFrom: tap \"From\" (or use the widget / Quick Settings tile) to move the newest file from the other profile's Download."
            textSize = 14f
            setTextColor(cSub)
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(howCard)

        // Bug (bottom-left): tap to copy logs; wiggles every 15 seconds
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            addView(BugView(this@MainActivity).apply {
                tint = cSub
                contentDescription = "Copy logs"
                isClickable = true
                background = RippleDrawable(
                    ColorStateList.valueOf((cSub and 0x00FFFFFF) or 0x33000000), null,
                    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) }
                )
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                setOnClickListener {
                    wiggle()
                    val cm = getSystemService(ClipboardManager::class.java)
                    cm.setPrimaryClip(ClipData.newPlainText("Connector log", Bridge.fullLog(this@MainActivity)))
                    Toast.makeText(this@MainActivity, "Logs copied", Toast.LENGTH_SHORT).show()
                }
            })
        })

        setContentView(scroll)
        try { Shizuku.addRequestPermissionResultListener(permListener) } catch (_: Throwable) {}
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(permListener) } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(18))
        background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(cCard) }
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    private fun button(label: String, fill: Int, fg: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = label
        isAllCaps = false
        textSize = 16f
        setTextColor(fg)
        stateListAnimator = null
        val shape = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(fill) }
        background = RippleDrawable(ColorStateList.valueOf((fg and 0x00FFFFFF) or 0x33000000), shape, null)
        layoutParams = LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(12); gravity = Gravity.CENTER }
        setOnClickListener { onClick() }
    }

    private fun colorOf(storage: String): Int = if (storage.endsWith("/0")) c0 else c10

    /** Colors a command line by the profile it touches (0 teal, 10 violet). */
    private fun lineColor(line: String): Int? {
        val mm = Regex("--user\\s+(\\d+)|/emulated/(\\d+)").find(line)
            ?: return if (line.startsWith("#")) cText else null
        val id = mm.groupValues[1].ifEmpty { mm.groupValues[2] }
        return when (id) { "0" -> c0; "10" -> c10; else -> null }
    }

    private val chips = LinkedHashMap<Folder, TextView>()

    private fun styleChip(tv: TextView, selected: Boolean) {
        val fill = if (selected) primary else tonal
        tv.setTextColor(if (selected) onPrimary else onTonal)
        tv.background = RippleDrawable(
            ColorStateList.valueOf(0x22000000),
            GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(fill) }, null
        )
    }

    private fun folderRow(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val current = Bridge.currentFolder(this)
        for (f in Folder.values()) {
            val tv = TextView(this).apply {
                this.text = f.label
                textSize = 15f
                gravity = Gravity.CENTER
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    if (f.ordinal > 0) marginStart = dp(8)
                }
                setOnClickListener {
                    Bridge.selectFolder(this@MainActivity, f)
                    chips.forEach { (k, v) -> styleChip(v, k == f) }
                }
            }
            styleChip(tv, f == current)
            chips[f] = tv
            row.addView(tv)
        }
        return row
    }

    private fun refresh() {
        val ready = Bridge.ready()
        val label = if (ready) "Shizuku ready" else "Shizuku not running or not granted"
        val s = SpannableString("\u25CF  $label")
        s.setSpan(ForegroundColorSpan(if (ready) green else red), 0, 1, 0)
        statusText.text = s
        grantBtn.visibility = if (ready) View.GONE else View.VISIBLE
    }

    private fun runAction(label: String, action: (Context) -> Bridge.Result) {
        if (busy) return
        typer.reset()
        if (!Bridge.ready()) {
            typer.enqueue("! Grant Shizuku access first", red)
            return
        }
        busy = true
        typer.enqueue("# $label", cText)
        Bridge.onLine = { line ->
            runOnUiThread { typer.enqueue(line, lineColor(line)) }
        }
        val app = applicationContext
        Thread {
            val r = try { action(app) } catch (e: Throwable) {
                Bridge.Result(false, e.message ?: "error")
            }
            runOnUiThread {
                Bridge.onLine = null
                if (r.ok) {
                    typer.enqueue("\u2713 Done", green)
                    if (r.name.isNotEmpty()) typer.enqueue("\u2192 ${r.name}", amber)
                } else {
                    typer.enqueue("\u2717 ${r.message}", red)
                }
                Haptics.done(app, r.ok)
                busy = false
            }
        }.start()
    }
}
