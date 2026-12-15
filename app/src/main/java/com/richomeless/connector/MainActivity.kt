package com.richomeless.connector

import android.app.Activity
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.ImageButton
import android.widget.Toast
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.drawable.GradientDrawable.OVAL
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import rikka.shizuku.Shizuku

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

    private lateinit var statusText: TextView
    private lateinit var grantBtn: Button
    private lateinit var resultText: TextView

    private val permListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(bg)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
            setOnApplyWindowInsetsListener { _, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                root.setPadding(dp(20) + b.left, dp(28) + b.top, dp(20) + b.right, dp(24) + b.bottom)
                insets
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
            runAction("Pulling...") { Bridge.pull(it) }
        }.also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) })
        root.addView(button("To ${Bridge.otherName}", tonal, onTonal) {
            runAction("Sending...") { Bridge.pushNewest(it) }
        })

        // How it works
        val howCard = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
        howCard.addView(TextView(this).apply {
            this.text = "How it works"
            textSize = 15f
            setTextColor(cText)
        })
        howCard.addView(TextView(this).apply {
            this.text = "To: share any file to Connector, or tap \"To\" to move the newest file in Download.\n\nFrom: tap \"From\" (or use the Quick Settings tile) to move the newest file from the other profile's Download."
            textSize = 14f
            setTextColor(cSub)
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(howCard)

        // Last result
        val resCard = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
        resCard.addView(TextView(this).apply {
            this.text = "Last result"
            textSize = 15f
            setTextColor(cText)
        })
        resultText = TextView(this).apply {
            textSize = 14f
            setTextColor(cSub)
            setPadding(0, dp(8), 0, 0)
            setTextIsSelectable(true)
        }
        resCard.addView(resultText)
        root.addView(resCard)

        // Bug button: copy logs
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            addView(ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_bug)
                setColorFilter(cSub)
                contentDescription = "Copy logs"
                background = RippleDrawable(
                    ColorStateList.valueOf((cSub and 0x00FFFFFF) or 0x33000000), null,
                    GradientDrawable().apply { shape = OVAL; setColor(0xFFFFFFFF.toInt()) }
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
        statusText.text = if (ready) "\u25CF  Shizuku ready" else "\u25CF  Shizuku not running or not granted"
        statusText.setTextColor(if (ready) cText else 0xFFB3261E.toInt())
        grantBtn.visibility = if (ready) View.GONE else View.VISIBLE
        resultText.text = Bridge.lastResult(this).ifEmpty { "Nothing yet" }
    }

    private fun runAction(label: String, action: (android.content.Context) -> Bridge.Result) {
        if (!Bridge.ready()) { resultText.text = "Grant Shizuku access first"; return }
        resultText.text = label
        val app = applicationContext
        Thread {
            action(app)
            runOnUiThread { resultText.text = Bridge.lastResult(app) }
        }.start()
    }
}
