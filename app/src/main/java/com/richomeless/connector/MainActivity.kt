package com.richomeless.connector

import android.animation.ArgbEvaluator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Selection
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.math.abs
import kotlin.math.exp

/** A colored range inside one line (start inclusive, end exclusive). */
class Seg(val start: Int, val end: Int, val color: Int)

/**
 * Types colored lines into [tv] character by character (one batch per display frame) while
 * [box] smoothly unfolds to the text height, so the result list drops open instead of jumping.
 */
class Typer(private val tv: TextView, private val box: View) : Choreographer.FrameCallback {
    private class Line(val text: String, val color: Int?, val segs: List<Seg>)

    private val queue = java.util.ArrayDeque<Line>()
    private val sb = SpannableStringBuilder()
    private var cur: Line? = null
    private var pos = 0
    private var curStart = 0
    private var span: ForegroundColorSpan? = null
    private var segSpans: Array<ForegroundColorSpan?> = arrayOfNulls(0)
    private var running = false
    private var lastNs = 0L
    private var h = -1f

    fun reset() {
        queue.clear(); sb.clear(); sb.clearSpans()
        cur = null; pos = 0; span = null
        start()
    }

    fun enqueue(text: String, color: Int? = null, segs: List<Seg> = emptyList()) {
        queue.add(Line(text, color, segs))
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
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE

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
                segSpans = arrayOfNulls(l.segs.size)
            }
            val c = cur!!
            sb.append(c.text[pos]); pos++; n--
            span?.let { sb.setSpan(it, curStart, sb.length, flags) }
            for (i in c.segs.indices) {
                val s = c.segs[i]
                if (pos > s.start) {
                    val sp = segSpans[i] ?: ForegroundColorSpan(s.color).also { segSpans[i] = it }
                    sb.setSpan(sp, curStart + s.start, curStart + minOf(pos, s.end), flags)
                }
            }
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
    private var statusMode = 0
    private var busy = false

    // counter (minus / number / plus) and folder toggle
    private lateinit var minusBtn: TextView
    private lateinit var plusBtn: TextView
    private lateinit var numberField: EditText
    private var numberHighlightColor: Int = Color.TRANSPARENT
    private lateinit var toggleBox: FrameLayout
    private lateinit var toggleLabel: TextView
    private lateinit var toggleBg: GradientDrawable
    private var weightAnim: ValueAnimator? = null
    private val sideW = 1.1f
    private val midW = 1.3f

    private val permListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        Bridge.otherId(this)
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(bg)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            isFocusable = true
            isFocusableInTouchMode = true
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
            // Content scrolls under the status bar: hide only the part it
            // collides with. The logo (left) reaches the bar first, then
            // full-width cards reach the right side too.
            setOnScrollChangeListener { _, _, y, _, _ -> applyStatusMode(y) }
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
            sp.setSpan(ForegroundColorSpan(storageColor(s0)), 0, s0.length, 0)
            sp.setSpan(ForegroundColorSpan(cSub), s0.length, s0.length + 5, 0)
            sp.setSpan(ForegroundColorSpan(storageColor(s1)), s0.length + 5, sp.length, 0)
            this.text = sp
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(4), 0, dp(20))
            setOnClickListener { showProfilePicker() }
        })
        root.addView(TextView(this).apply {
            text = "Tap the paths above to choose the other profile"
            textSize = 12f
            setTextColor(cSub)
            setPadding(dp(4), 0, 0, dp(4))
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

        // Actions: "From Profile 11" with the profile part in its color
        val otherPart = if (Bridge.meId == 0) "Profile ${Bridge.otherIdValue}" else "Main"
        val otherColor = if (Bridge.meId == 0) c10 else c0
        fun actionLabel(verb: String): SpannableString {
            val sp = SpannableString("$verb $otherPart")
            sp.setSpan(ForegroundColorSpan(otherColor), verb.length + 1, sp.length, 0)
            return sp
        }
        root.addView(button("From $otherPart", primary, onPrimary) {
            runAction("From $otherPart") { Bridge.pull(it) }
        }.apply { text = actionLabel("From") }
            .also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) })
        root.addView(button("To $otherPart", tonal, onTonal) {
            runAction("To $otherPart") { Bridge.pushNewest(it) }
        }.apply { text = actionLabel("To") })

        // Counter (how many newest files) + folder toggle
        root.addView(TextView(this).apply {
            this.text = "Files to move  \u00B7  Folder"
            textSize = 13f
            setTextColor(cSub)
            setPadding(dp(4), dp(16), 0, dp(6))
        })
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(52))
            addView(counterGroup())
            addView(folderToggle())
        })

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
            this.text = "To: share any file to Connector, or tap \"To\" to move the newest files of the selected folder.\n\nFrom: tap \"From\" (or use the widget / Quick Settings tile) to move the newest files from the other profile.\n\nThe number sets how many of the newest files move each time.\n\nLong-press the folder button to add, edit or remove folders (up to three), each with any path and name."
            textSize = 14f
            setTextColor(cSub)
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(howCard)
        root.addView(aboutFooter())

        // Bug (bottom-right): tap to copy logs; wiggles every 15 seconds
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.END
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
                    Haptics.blip(this@MainActivity)
                    bugChirp()
                    val cm = getSystemService(ClipboardManager::class.java)
                    cm.setPrimaryClip(ClipData.newPlainText("Connector log", Bridge.fullLog(this@MainActivity)))
                    typer.enqueue("$ Logs copied", green, segsFor("$ Logs copied"))
                }
            })
        })

        setContentView(scroll)
        try { Shizuku.addRequestPermissionResultListener(permListener) } catch (_: Throwable) {}
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (::scroll.isInitialized) applyStatusMode(scroll.scrollY)
    }

    override fun onPause() {
        // The disable flags are system-wide; never leave them set.
        if (statusMode != 0) {
            statusMode = 0
            Bridge.setStatusBarMode(0)
        }
        super.onPause()
    }

    private fun applyStatusMode(scrollY: Int) {
        val mode = when {
            scrollY > dp(110) -> 2   // cards under the right side too
            scrollY > dp(24) -> 1    // logo under clock + notifications
            else -> 0
        }
        if (mode != statusMode) {
            statusMode = mode
            Bridge.setStatusBarMode(mode)
        }
    }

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

    /** A tiny two-note bug chirp, synthesized so no audio asset is needed. */
    private fun bugChirp() {
        Thread {
            try {
                val rate = 44100
                val frames = (rate * 0.22).toInt()
                val buf = ShortArray(frames)
                var phase = 0.0
                for (i in 0 until frames) {
                    val t = i.toDouble() / rate
                    val (freq, amp) = when {
                        t < 0.09 -> (1600 + 900 * (t / 0.09)) to kotlin.math.sin(Math.PI * t / 0.09)
                        t < 0.11 -> 0.0 to 0.0
                        else -> (2100 + 900 * ((t - 0.11) / 0.11)) to
                            kotlin.math.sin(Math.PI * (t - 0.11) / 0.11)
                    }
                    phase += 2 * Math.PI * freq / rate
                    buf[i] = (kotlin.math.sin(phase) * amp * 0.25 * Short.MAX_VALUE).toInt().toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(buf.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(buf, 0, buf.size)
                track.play()
                Thread.sleep(350)
                track.release()
            } catch (_: Throwable) {
            }
        }.start()
    }

    /** Credits + GitHub link, centered under the cards. */
    private fun aboutFooter() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) }

        fun pill(label: String, desc: String, onClick: (TextView) -> Unit) =
            TextView(this@MainActivity).apply {
                text = label
                textSize = 14f
                setTextColor(onTonal)
                setPadding(dp(18), dp(11), dp(18), dp(11))
                isClickable = true
                contentDescription = desc
                val shape = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(tonal) }
                background = RippleDrawable(
                    ColorStateList.valueOf((onTonal and 0x00FFFFFF) or 0x33000000), shape, null
                )
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    marginStart = dp(4); marginEnd = dp(4)
                }
                setOnClickListener { onClick(this) }
            }

        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            addView(pill("GitHub \u2197", "Open Connector on GitHub") {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/richomeless/Connector")))
                } catch (_: Throwable) {
                    Toast.makeText(this@MainActivity, "No browser found", Toast.LENGTH_SHORT).show()
                }
            })
            addView(pill("Check for updates", "Check GitHub for a newer Connector") { tv ->
                Updater.onTap(this@MainActivity) { label -> tv.text = label }
            })
        })

        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (_: Throwable) {
            null
        }
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        addView(TextView(this@MainActivity).apply {
            text = listOfNotNull(version?.let { "Connector v$it" }, "\u00A9 $year richomeless")
                .joinToString("  \u00B7  ")
            textSize = 12.5f
            setTextColor(cSub)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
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

    // ---------------------------------------------------------------- counter: [ - ][ N ][ + ]

    private fun segBg(fill: Int, tl: Float, tr: Float, br: Float, bl: Float) = GradientDrawable().apply {
        cornerRadii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
        setColor(fill)
    }

    private fun animWeights(targets: Map<View, Float>, dur: Long, interp: TimeInterpolator) {
        weightAnim?.cancel()
        val starts = HashMap<View, Float>()
        for (v in targets.keys) starts[v] = (v.layoutParams as LinearLayout.LayoutParams).weight
        weightAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            interpolator = interp
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                for ((v, to) in targets) {
                    val from = starts[v] ?: to
                    val lp = v.layoutParams as LinearLayout.LayoutParams
                    lp.weight = (from + (to - from) * f).coerceAtLeast(0.2f)
                    v.layoutParams = lp
                }
            }
            start()
        }
    }

    private fun sideButton(label: String, bgShape: GradientDrawable, step: Int): TextView =
        TextView(this).apply {
            this.text = label
            textSize = 24f
            gravity = Gravity.CENTER
            isClickable = true
            setTextColor(onTonal)
            background = bgShape
            layoutParams = LinearLayout.LayoutParams(0, -1, sideW)
            // Press: this button grows toward the number cell and squeezes it,
            // so the pink cell dances; release: spring back. The number itself
            // stays centered in the cell (see setHorizontallyScrolling below).
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        Haptics.tick(this@MainActivity)
                        startHold(step)
                        animWeights(mapOf(v to 1.85f, numberField to 0.85f), 150, DecelerateInterpolator())
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        stopHold()
                        animWeights(mapOf(v to sideW, numberField to midW), 420, OvershootInterpolator(3f))
                    }
                }
                false
            }
            setOnClickListener { if (holdFired) holdFired = false else stepCount(step) }
        }

    private fun counterGroup(): LinearLayout {
        val o = dp(24).toFloat()
        val i = dp(6).toFloat()
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, -1, 1.3f)
        }
        numberField = EditText(this).apply {
            numberHighlightColor = highlightColor
            setText(Bridge.getCount(this@MainActivity).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine()
            // No horizontal text scrolling: the layout is always the cell width,
            // so gravity CENTER keeps the number dead center while the cell
            // is squeezed by the +/- animation, instead of drifting to an edge.
            setHorizontallyScrolling(false)
            setSelectAllOnFocus(true)
            isCursorVisible = false
            highlightColor = Color.TRANSPARENT
            // Not focusable at all while not editing, so no selection or caret can
            // be painted. Tapping the field turns focus back on (see touch listener).
            isFocusable = false
            isFocusableInTouchMode = false
            setOnTouchListener { v, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN && !v.isFocusable) {
                    v.isFocusable = true
                    v.isFocusableInTouchMode = true
                    v.requestFocus()
                    v.post {
                        (v as EditText).selectAll()
                        getSystemService(InputMethodManager::class.java)
                            .showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
                false
            }
            setOnClickListener { selectAll() }
            gravity = Gravity.CENTER
            textSize = 20f
            setTextColor(onPrimary)
            background = segBg(primary, i, i, i, i)
            setPadding(0, 0, 0, 0)
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(2))
            layoutParams = LinearLayout.LayoutParams(0, -1, midW).apply { marginStart = dp(3); marginEnd = dp(3) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val n = s?.toString()?.toIntOrNull() ?: return
                    Bridge.setCount(this@MainActivity, n)
                }
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    dismissNumberEditing()
                    true
                } else false
            }
            setOnFocusChangeListener { _, has ->
                // The caret and the selection highlight only exist while editing.
                // Collapsing the selection is not enough on its own: the highlight
                // can stay painted, so remove the selection markers entirely and
                // make the highlight transparent until the field is focused again.
                isCursorVisible = has
                if (has) {
                    highlightColor = numberHighlightColor
                    invalidate()
                } else {
                    highlightColor = Color.TRANSPARENT
                    setText(Bridge.getCount(this@MainActivity).toString())
                    Selection.removeSelection(text)
                    invalidate()
                    // Anything Android re-applies while focus settles gets removed too,
                    // unless the user has already tapped back into the field.
                    post {
                        if (!hasFocus()) {
                            isFocusable = false
                            isFocusableInTouchMode = false
                            Selection.removeSelection(text)
                            highlightColor = Color.TRANSPARENT
                            invalidate()
                        }
                    }
                }
            }
        }
        minusBtn = sideButton("\u2212", segBg(tonal, o, i, i, o), -1)
        plusBtn = sideButton("+", segBg(tonal, i, o, o, i), +1)
        group.addView(minusBtn)
        group.addView(numberField)
        group.addView(plusBtn)
        return group
    }

    // Hold a +/- button: repeating starts after 100ms, then steps stay slow —
    // the interval only eases from 350ms down to a 200ms floor, so even after
    // several steps the number never races. A tick on every step.
    private val holdHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var holdFired = false
    private var holdDelay = 350L
    private var holdRunnable: Runnable? = null

    private fun startHold(step: Int) {
        holdFired = false
        holdDelay = 350L
        val r = object : Runnable {
            override fun run() {
                holdFired = true
                stepCount(step)
                Haptics.tick(this@MainActivity)
                holdDelay = (holdDelay * 0.92f).toLong().coerceAtLeast(200L)
                holdHandler.postDelayed(this, holdDelay)
            }
        }
        holdRunnable = r
        holdHandler.postDelayed(r, 100L)
    }

    private fun stopHold() {
        holdRunnable?.let { holdHandler.removeCallbacks(it) }
        holdRunnable = null
    }

    /**
     * End number editing completely: collapse the selection, hide the caret,
     * drop focus and hide the keyboard, leaving no trace of the tap on the field.
     */
    private fun dismissNumberEditing() {
        if (!::numberField.isInitialized) return
        Selection.removeSelection(numberField.text)
        numberField.highlightColor = Color.TRANSPARENT
        numberField.isCursorVisible = false
        if (numberField.hasFocus()) numberField.clearFocus()
        if (::scroll.isInitialized) scroll.requestFocus()
        // Fully unfocusable until the field itself is tapped again: an
        // unfocusable EditText cannot paint a selection or a caret.
        numberField.isFocusable = false
        numberField.isFocusableInTouchMode = false
        getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(numberField.windowToken, 0)
        window.insetsController?.hide(WindowInsets.Type.ime())
        numberField.invalidate()
        numberField.post {
            if (!numberField.hasFocus()) {
                numberField.isFocusable = false
                numberField.isFocusableInTouchMode = false
                Selection.removeSelection(numberField.text)
                numberField.highlightColor = Color.TRANSPARENT
                numberField.invalidate()
            }
        }
    }

    /** Tap anywhere outside the number field: end editing (see [dismissNumberEditing]). */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val down = ev.actionMasked == MotionEvent.ACTION_DOWN ||
            ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        if (down && ::numberField.isInitialized) {
            val editing = numberField.hasFocus() || numberField.isFocusable ||
                numberField.isCursorVisible ||
                numberField.selectionStart != numberField.selectionEnd
            if (editing) {
                // Compare in screen coordinates, the same space as rawX/rawY.
                val loc = IntArray(2)
                numberField.getLocationOnScreen(loc)
                val inside = ev.rawX >= loc[0] && ev.rawX < loc[0] + numberField.width &&
                    ev.rawY >= loc[1] && ev.rawY < loc[1] + numberField.height
                if (!inside) dismissNumberEditing()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun stepCount(step: Int) {
        val cur = numberField.text.toString().toIntOrNull() ?: Bridge.getCount(this)
        val n = (cur + step).coerceIn(1, 99)
        numberField.setText(n.toString())
        // +/- is "outside the number": never bring back the caret or a selection.
        if (numberField.hasFocus()) {
            numberField.isCursorVisible = true
            numberField.highlightColor = numberHighlightColor
            numberField.setSelection(numberField.text.length)
        } else {
            numberField.isCursorVisible = false
            numberField.highlightColor = Color.TRANSPARENT
            numberField.isFocusable = false
            numberField.isFocusableInTouchMode = false
            Selection.removeSelection(numberField.text)
        }
        numberField.requestLayout()
        numberField.invalidate()
        Bridge.setCount(this, n)
        // The little scale pulse on every step, around the cell center.
        // Keep the horizontal growth inside the 3dp side margins so the pink
        // cell grows a bit without ever touching the +/- buttons; the extra
        // growth goes vertical, where there is room.
        numberField.animate().cancel()
        numberField.animate().scaleX(1.06f).scaleY(1.12f).setDuration(90).withEndAction {
            numberField.animate().scaleX(1f).scaleY(1f).setDuration(260)
                .setInterpolator(OvershootInterpolator(3f)).start()
        }.start()
    }

    // ---------------------------------------------------------------- folder toggle

    private fun fillFor(f: Folder) = when (f) {
        Folder.SCREENSHOTS -> primary
        Folder.CUSTOM -> getColor(if (night) android.R.color.system_accent3_700 else android.R.color.system_accent3_200)
        Folder.DOWNLOAD -> tonal
    }
    private fun fgFor(f: Folder) = when (f) {
        Folder.SCREENSHOTS -> onPrimary
        Folder.CUSTOM -> getColor(if (night) android.R.color.system_accent3_100 else android.R.color.system_accent3_900)
        Folder.DOWNLOAD -> onTonal
    }

    private fun folderToggle(): View {
        val f0 = Bridge.currentFolder(this)
        toggleBg = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(fillFor(f0)) }
        toggleLabel = TextView(this).apply {
            this.text = Bridge.folderLabel(this@MainActivity)
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(fgFor(f0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        toggleBox = FrameLayout(this).apply {
            background = toggleBg
            isClickable = true
            addView(toggleLabel)
            layoutParams = LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(8) }
            // squeeze inward while pressed, spring back with overshoot on release
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        Haptics.blip(this@MainActivity)
                        v.animate().scaleX(0.86f).scaleY(0.86f)
                            .setDuration(120).setInterpolator(DecelerateInterpolator()).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(450).setInterpolator(OvershootInterpolator(4f)).start()
                }
                false
            }
            setOnClickListener { toggleFolder() }
            setOnLongClickListener {
                Haptics.blip(this@MainActivity)
                askSlotPath(Bridge.currentFolder(this@MainActivity))
                true
            }
        }
        return toggleBox
    }

    private fun toggleFolder() {
        val cur = Bridge.currentFolder(this)
        val slots = Bridge.enabledSlots(this)
        val next = slots[(slots.indexOf(cur) + 1) % slots.size]
        Bridge.selectFolder(this, next)
        showFolder(cur, next)
    }

    /** Long-press on the folder button: path first, then a display name. */

    /** Choose which profile (user id) files move to/from: 10, 11, 12... */
    private var autoDetectDone = false

    /** Auto-detect the other profile; ask only when there are several. */
    private fun autoDetectProfile() {
        if (autoDetectDone || !Bridge.ready()) return
        autoDetectDone = true
        Thread {
            val options = Bridge.detectUsers()
            if (options.isEmpty()) return@Thread
            val current = Bridge.otherId(this)
            when {
                options.size == 1 && options[0].first != current -> {
                    Bridge.setOtherId(this, options[0].first, explicit = false)
                    runOnUiThread { recreate() }
                }
                options.size > 1 && !Bridge.hasExplicitOtherId(this) ->
                    runOnUiThread { showProfilePicker() }
            }
        }.start()
    }

    private fun showProfilePicker() {
        Thread {
            val detected = if (Bridge.ready()) Bridge.detectUsers() else emptyList()
            val options = if (detected.isNotEmpty()) detected
                          else (10..13).map { it to "" }
            runOnUiThread {
                val current = Bridge.otherId(this)
                val labels = options.map { (id, name) ->
                    val base = if (name.isEmpty()) "Profile $id" else "Profile $id \u00B7 $name"
                    if (id == current) "$base  \u2713" else base
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Other profile")
                    .setItems(labels) { _, which ->
                        Bridge.setOtherId(this, options[which].first)
                        recreate()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }.start()
    }

    private fun askSlotPath(target: Folder, adding: Boolean = false) {
        val input = EditText(this).apply {
            hint = "Download"
            if (!adding) setText(Bridge.slotPath(this@MainActivity, target).trim('/'))
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        lateinit var dialog: AlertDialog
        fun smallButton(label: String, color: Int, onClick: () -> Unit) =
            TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(color)
                setPadding(dp(4), dp(10), dp(4), dp(2))
                isClickable = true
                setOnClickListener { dialog.dismiss(); onClick() }
            }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(input)
            if (!adding) {
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(smallButton("Remove", red) {
                        val name = Bridge.slotName(this@MainActivity, target)
                        Bridge.removeSlot(this@MainActivity, target)
                        showFolder(target, Bridge.currentFolder(this@MainActivity))
                        Toast.makeText(this@MainActivity, "Removed $name", Toast.LENGTH_SHORT).show()
                    })
                    addView(View(this@MainActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                    Bridge.emptySlot(this@MainActivity)?.let { empty ->
                        addView(smallButton("Add new folder", primary) {
                            askSlotPath(empty, adding = true)
                        })
                    }
                })
            }
        }
        dialog = AlertDialog.Builder(this)
            .setTitle(if (adding) "Add a folder path" else "Edit ${Bridge.slotName(this, target)} path")
            .setMessage("Relative to internal storage, e.g. Download. " +
                "Files move between this same folder in both profiles.")
            .setView(body)
            .setPositiveButton("Next") { _, _ ->
                val rel = Bridge.normalizePath(input.text.toString())
                if (rel == null) {
                    Toast.makeText(this, "That path does not look usable", Toast.LENGTH_SHORT).show()
                } else {
                    askSlotName(target, rel, adding)
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
    }

    private fun askSlotName(target: Folder, rel: String, adding: Boolean = false) {
        // Suggest the last path segment as the button name for a new folder,
        // e.g. Pictures/screenshots -> screenshots.
        val suggested = rel.trim('/').substringAfterLast('/')
        val input = EditText(this).apply {
            hint = suggested
            setText(if (adding) suggested else Bridge.slotName(this@MainActivity, target))
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle("Name this folder")
            .setMessage(rel)
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                    .ifEmpty { rel.trim('/').substringAfterLast('/') }
                val cur = Bridge.currentFolder(this)
                Bridge.setSlot(this, target, rel, name)
                showFolder(cur, target)
                Toast.makeText(this, "$name \u2192 $rel", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Back") { _, _ -> askSlotPath(target, adding) }
            .show()
    }

    private fun showFolder(cur: Folder, next: Folder) {

        ValueAnimator.ofObject(ArgbEvaluator(), fillFor(cur), fillFor(next)).apply {
            duration = 280
            addUpdateListener { toggleBg.setColor(it.animatedValue as Int) }
            start()
        }
        ValueAnimator.ofObject(ArgbEvaluator(), fgFor(cur), fgFor(next)).apply {
            duration = 280
            addUpdateListener { toggleLabel.setTextColor(it.animatedValue as Int) }
            start()
        }
        // label slides out upward and the new one rises in with a little overshoot
        toggleLabel.animate().cancel()
        toggleLabel.animate().alpha(0f).translationY(-dp(12).toFloat()).setDuration(100).withEndAction {
            toggleLabel.text = Bridge.folderLabel(this@MainActivity)
            toggleLabel.translationY = dp(12).toFloat()
            toggleLabel.animate().alpha(1f).translationY(0f).setDuration(280)
                .setInterpolator(OvershootInterpolator(2.5f)).start()
        }.start()
    }

    // ---------------------------------------------------------------- result coloring

    private fun userColor(id: String): Int = if (id == "0") c0 else c10
    private fun storageColor(storage: String): Int = if (storage.endsWith("/0")) c0 else c10

    /** Red "$" at the start of every command; only "--user N" and "/emulated/N" get the profile color. */
    private fun segsFor(line: String): List<Seg> {
        val out = ArrayList<Seg>()
        if (line.startsWith("$")) out.add(Seg(0, 1, red))
        for (m in Regex("--user\\s+(\\d+)").findAll(line)) {
            userColor(m.groupValues[1])?.let { out.add(Seg(m.range.first, m.range.last + 1, it)) }
        }
        for (m in Regex("/emulated/(\\d+)").findAll(line)) {
            userColor(m.groupValues[1])?.let { out.add(Seg(m.range.first, m.range.last + 1, it)) }
        }
        return out
    }

    private fun refresh() {
        autoDetectProfile()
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
        typer.enqueue("# $label  x${Bridge.getCount(this)}  ${Bridge.folderLabel(this)}", cText)
        Bridge.onLine = { line ->
            runOnUiThread {
                typer.enqueue(line, if (line.startsWith("#")) cText else null, segsFor(line))
            }
        }
        val app = applicationContext
        Thread {
            val r = try { action(app) } catch (e: Throwable) {
                Bridge.Result(false, e.message ?: "error")
            }
            runOnUiThread {
                Bridge.onLine = null
                if (r.ok) typer.enqueue("\u2713 Done", green)
                else typer.enqueue("\u2717 ${r.message}", red)
                for (n in r.names) typer.enqueue("\u2192 $n", amber)
                Haptics.done(app, r.ok)
                busy = false
            }
        }.start()
    }
}
