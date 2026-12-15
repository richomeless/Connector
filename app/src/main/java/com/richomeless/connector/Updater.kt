package com.richomeless.connector

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from GitHub Releases: check the latest release, download its
 * APK, and hand it to the system PackageInstaller. This is the app's only
 * use of the internet, and it only runs when the user taps the button.
 * Installing needs the per-app "install unknown apps" grant, asked for once.
 */
object Updater {

    private const val LATEST =
        "https://api.github.com/repos/richomeless/Connector/releases/latest"
    private val main = Handler(Looper.getMainLooper())

    private var pendingTag: String? = null
    private var pendingUrl: String? = null
    private var busy = false

    /** One tap checks; when an update is waiting, the next tap installs it. */
    fun onTap(ctx: Context, setLabel: (String) -> Unit) {
        if (busy) return
        val url = pendingUrl
        if (url != null) install(ctx, url, setLabel) else check(ctx, setLabel)
    }

    private fun check(ctx: Context, setLabel: (String) -> Unit) {
        busy = true
        setLabel("Checking\u2026")
        Thread {
            try {
                val (tag, apk) = latestRelease()
                val current = ctx.packageManager
                    .getPackageInfo(ctx.packageName, 0).versionName ?: "0"
                main.post {
                    busy = false
                    when {
                        apk == null -> setLabel("No APK in $tag")
                        isNewer(tag, current) -> {
                            pendingTag = tag
                            pendingUrl = apk
                            setLabel("Update to $tag \u2014 tap to install")
                        }
                        else -> setLabel("Up to date \u2713  v$current")
                    }
                }
            } catch (e: Throwable) {
                main.post {
                    busy = false
                    val why = e.message?.take(60) ?: e.javaClass.simpleName
                    setLabel("Check failed: $why \u2014 tap to retry")
                }
            }
        }.start()
    }

    private fun install(ctx: Context, url: String, setLabel: (String) -> Unit) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                ctx,
                "Allow Connector to install updates, then tap again",
                Toast.LENGTH_LONG
            ).show()
            try {
                ctx.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${ctx.packageName}")
                    )
                )
            } catch (_: Throwable) {
            }
            return
        }
        busy = true
        setLabel("Downloading $pendingTag\u2026")
        Thread {
            try {
                val file = File(ctx.cacheDir, "connector-update.apk")
                download(url, file) { pct ->
                    main.post { setLabel("Downloading $pendingTag\u2026 $pct%") }
                }
                installApk(ctx, file)
                main.post {
                    busy = false
                    setLabel("Installing $pendingTag\u2026")
                }
            } catch (e: Throwable) {
                main.post {
                    busy = false
                    setLabel("Download failed \u2014 tap to retry")
                }
            }
        }.start()
    }

    private fun installApk(ctx: Context, file: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        ).apply { setAppPackageName(ctx.packageName) }
        val session = installer.openSession(installer.createSession(params))
        session.use { s ->
            file.inputStream().use { input ->
                s.openWrite("connector", 0, file.length()).use { out ->
                    input.copyTo(out)
                    s.fsync(out)
                }
            }
            val intent = Intent(ctx, InstallReceiver::class.java)
            val pending = PendingIntent.getBroadcast(
                ctx, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            s.commit(pending.intentSender)
        }
    }

    /**
     * Latest tag + APK URL. Tries the GitHub API first; if that is refused
     * (rate limit, blocked, …) falls back to the /releases/latest redirect,
     * which needs no API quota.
     */
    private fun latestRelease(): Pair<String, String?> {
        try {
            val json = JSONObject(get(LATEST))
            val tag = json.getString("tag_name")
            var apk: String? = null
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk")) {
                    apk = a.getString("browser_download_url")
                    break
                }
            }
            return tag to apk
        } catch (apiError: Throwable) {
            val conn = URL("https://github.com/richomeless/Connector/releases/latest")
                .openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Connector")
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            val location = conn.getHeaderField("Location")
                ?: throw apiError
            val tag = location.substringAfterLast("/tag/").substringBefore('?')
            if (tag.isEmpty() || tag == location) throw apiError
            val apk = "https://github.com/richomeless/Connector/releases/download/" +
                "$tag/Connector-$tag.apk"
            return tag to apk
        }
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Connector")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        if (conn.responseCode != 200) {
            throw IllegalStateException("HTTP ${conn.responseCode} from GitHub")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun download(url: String, file: File, onProgress: (Int) -> Unit) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Connector")
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var lastPct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
        }
        if (file.length() == 0L) throw IllegalStateException("empty download")
    }

    private fun isNewer(tag: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v")
            .split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(tag)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
