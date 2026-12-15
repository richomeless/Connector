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
import android.text.style.ForegroundColorSpan
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/** Types queued lines into a TextView character by character, one batch per display frame. */
class Typer(private val tv: TextView) : Choreographer.FrameCallback {
    private val queue = java.util.ArrayDeque<String>()
    private val shown = StringBuilder()
    private var cur: String? = null
    private var pos = 0
    private var running = false

    fun reset() {
        queue.clear(); shown.setLength(0); cur = null; pos = 0; tv.text = ""
    }

    fun enqueue(line: String) {
        queue.add(line)
        if (!running) {
            running = true
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        var backlog = 0
        for (q in queue) backlog += q.length
        cur?.let { backlog += it.length - pos }
        var n = (2 + backlog / 30).coerceAtMost(48)
        while (n > 0) {
            if (cur == null) {
                cur = queue.poll() ?: break
                pos = 0
            }
            val c = cur!!
            shown.append(c[pos]); pos++; n--
            if (pos >= c.length) { shown.append('\n'); cur = null }
        }
        if (shown.length > 5000) shown.delete(0, shown.length - 4000)
        val busy = cur != null || queue.isNotEmpty()
        tv.text = if (busy) shown.toString() + "\u258C" else shown.toString().trimEnd()
        if (busy) Choreographer.getInstance().postFrameCallback(this) else running = false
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

        root.addView(TextView(this).apply {
            this.text = "Connector"
            textSize = 34f
            setTextColor(cText)
        })
        root.addView(TextView(this).apply {
            this.text = "This profile: ${Bridge.meLabel}  \u2194  ${Bridge.otherLabel}"
            textSize = 15f
            setTextColor(cSub)
            setPadding(0, dp(2), 0, dp(20))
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

        // Live result (typewriter)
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
        }
        resCard.addView(resultText)
        root.addView(resCard)
        typer = Typer(resultText)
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

        // Bug button (bottom-left): copy logs
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            addView(ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_bug)
                setColorFilter(cSub)
                contentDescription = "Copy logs"
                background = RippleDrawable(
                    ColorStateList.valueOf((cSub and 0x00FFFFFF) or 0x33000000), null,
                    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) }
                )
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                setOnClickListener {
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
            typer.enqueue("! Grant Shizuku access first")
            return
        }
        busy = true
        typer.enqueue("# $label")
        Bridge.onLine = { line -> runOnUiThread { typer.enqueue(line) } }
        val app = applicationContext
        Thread {
            val r = try { action(app) } catch (e: Throwable) {
                Bridge.Result(false, e.message ?: "error")
            }
            runOnUiThread {
                Bridge.onLine = null
                typer.enqueue((if (r.ok) "\u2713 " else "\u2717 ") + r.message)
                busy = false
            }
        }.start()
    }
}
