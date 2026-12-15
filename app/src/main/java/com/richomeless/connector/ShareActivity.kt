package com.richomeless.connector

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

class ShareActivity : Activity() {

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uris = ArrayList<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND ->
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE ->
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
        }

        if (uris.isEmpty()) { toast("Nothing to send"); finish(); return }
        if (!Bridge.ready()) {
            toast("Open Connector and grant Shizuku access first")
            finish(); return
        }

        toast("Sending ${uris.size} file(s)...")
        val app = applicationContext
        Thread {
            var ok = 0
            var lastError = ""
            for (u in uris) {
                val r = try { Bridge.push(app, u) } catch (e: Throwable) {
                    Bridge.Result(false, e.message ?: "error")
                }
                if (r.ok) ok++ else lastError = r.message
            }
            Haptics.done(app, ok == uris.size)
            runOnUiThread {
                toast(
                    if (ok == uris.size) "Sent $ok file(s) to the other profile"
                    else "Sent $ok/${uris.size}. $lastError"
                )
                finish()
            }
        }.start()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
