package com.richomeless.connector

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var log: TextView

    private val permListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 2, pad, pad)
        }
        status = TextView(this).apply { textSize = 16f }
        val grant = Button(this).apply {
            text = "Grant Shizuku access"
            setOnClickListener {
                try { Shizuku.requestPermission(1) } catch (_: Throwable) {}
            }
        }
        val pull = Button(this).apply {
            text = "Pull newest from Secure Folder Download"
            setOnClickListener { doPull() }
        }
        val hint = TextView(this).apply {
            text = "Send: share any file to Connector.\nReceive: save the file in the Secure Folder's Download, then tap Pull here or use the \"Pull from Vault\" Quick Settings tile."
            textSize = 13f
            setPadding(0, pad, 0, pad)
        }
        log = TextView(this).apply { textSize = 14f }
        root.addView(status); root.addView(grant); root.addView(pull); root.addView(hint); root.addView(log)
        setContentView(root)
        try { Shizuku.addRequestPermissionResultListener(permListener) } catch (_: Throwable) {}
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(permListener) } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun refresh() {
        status.text = when {
            Bridge.ready() -> "Shizuku: ready"
            else -> "Shizuku: not running or not granted"
        }
    }

    private fun doPull() {
        if (!Bridge.ready()) { log.text = "Grant Shizuku access first"; return }
        log.text = "Pulling..."
        val app = applicationContext
        Thread {
            val r = try { Bridge.pull(app) } catch (e: Throwable) {
                Bridge.Result(false, e.message ?: "error")
            }
            runOnUiThread { log.text = if (r.ok) "Pulled: ${r.message}" else r.message }
        }.start()
    }
}
