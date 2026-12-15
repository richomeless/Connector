package com.richomeless.connector

import android.app.Activity
import android.os.Bundle
import android.widget.Toast

/** Invisible activity launched by the widget buttons: runs one transfer, shows a toast, finishes. */
class ActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent.getStringExtra("action") ?: "pull"
        if (!Bridge.ready()) {
            toast("Open Connector and grant Shizuku access first")
            finish(); return
        }
        toast(if (action == "push") "Sending to ${Bridge.otherName}..." else "Pulling from ${Bridge.otherName}...")
        val app = applicationContext
        Thread {
            val r = try {
                if (action == "push") Bridge.pushNewest(app) else Bridge.pull(app)
            } catch (e: Throwable) {
                Bridge.Result(false, e.message ?: "error")
            }
            Haptics.done(app, r.ok)
            runOnUiThread {
                toast(if (r.ok) r.message else "Failed: ${r.message.take(160)}")
                finish()
            }
        }.start()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
