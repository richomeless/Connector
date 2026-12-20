package com.richomeless.connector

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import rikka.shizuku.Shizuku
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Which folder is transferred. */
enum class Folder(val label: String, val srcWhere: String, val dstRel: String) {
    DOWNLOAD("Download", "relative_path='Download/'", "Download/"),
    SCREENSHOTS(
        "Screenshots",
        "(relative_path='Pictures/Screenshots/' OR relative_path='DCIM/Screenshots/')",
        "Pictures/Screenshots/"
    ),
    // Path and display name come from prefs; see Bridge.spec.
    CUSTOM("Custom", "", "")
}

/**
 * Moves files between profile 0 (main) and profile 10 (Secure Folder) through Shizuku.
 * Each copy of the app always talks to the OTHER profile.
 */
object Bridge {
    private const val FILES = "content://media/external/file"
    private const val DOWNLOADS = "content://media/external/downloads"
    private const val IMAGES = "content://media/external/images/media"

    class Result(val ok: Boolean, val message: String, val names: List<String> = emptyList()) {
        val name: String get() = names.firstOrNull() ?: ""
    }
    private class Out(val out: String, val err: String)

    @Volatile private var folder = Folder.DOWNLOAD

    /** Effective folder: label, source query and destination relative path. */
    class Spec(val label: String, val srcWhere: String, val dstRel: String, val isShots: Boolean)

    @Volatile private var spec = Spec(
        Folder.DOWNLOAD.label, Folder.DOWNLOAD.srcWhere, Folder.DOWNLOAD.dstRel, false
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("log", Context.MODE_PRIVATE)

    fun currentFolder(ctx: Context): Folder {
        val f = try {
            Folder.valueOf(prefs(ctx).getString("folder", "DOWNLOAD")!!)
        } catch (_: Throwable) { Folder.DOWNLOAD }
        return if (slotEnabled(ctx, f)) f
               else Folder.entries.firstOrNull { slotEnabled(ctx, it) } ?: Folder.DOWNLOAD
    }

    /**
     * Which slots exist. A fresh install starts with Download only;
     * Screenshots and a custom folder are added by long-press. Installs
     * from before slots existed keep Download + Screenshots (+ custom).
     */
    fun slotEnabled(ctx: Context, f: Folder): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean("slots_v2", false)) {
            val legacy = listOf("folder", "custom_path", "last", "history", "count")
                .any { p.contains(it) }
            p.edit()
                .putBoolean("slots_v2", true)
                .putBoolean("slot_download_enabled", true)
                .putBoolean("slot_shots_enabled", legacy)
                .putBoolean("custom_enabled", customPathRaw(ctx).isNotEmpty())
                .apply()
        }
        return p.getBoolean(slotKey(f) + "_enabled", f == Folder.DOWNLOAD)
    }

    private fun customPathRaw(ctx: Context): String =
        prefs(ctx).getString("custom_path", "") ?: ""

    fun enabledSlots(ctx: Context): List<Folder> =
        Folder.entries.filter { slotEnabled(ctx, it) }

    /** First empty slot a new folder can be added into, if any. */
    fun emptySlot(ctx: Context): Folder? =
        listOf(Folder.CUSTOM, Folder.SCREENSHOTS, Folder.DOWNLOAD)
            .firstOrNull { !slotEnabled(ctx, it) }

    /** Remove a slot. The last remaining slot resets to plain Download. */
    fun removeSlot(ctx: Context, f: Folder) {
        val p = prefs(ctx)
        if (enabledSlots(ctx).size <= 1) {
            p.edit()
                .putBoolean("slot_download_enabled", true)
                .remove("slot_download_path").remove("slot_download_name")
                .putString("folder", Folder.DOWNLOAD.name)
                .apply()
            return
        }
        p.edit()
            .putBoolean(slotKey(f) + "_enabled", false)
            .remove(slotKey(f) + "_path")
            .remove(slotKey(f) + "_name")
            .apply()
        if (p.getString("folder", null) == f.name) {
            selectFolder(ctx, enabledSlots(ctx).first())
        }
    }

    fun selectFolder(ctx: Context, f: Folder) { prefs(ctx).edit().putString("folder", f.name).apply() }

    /**
     * Each of the three folder slots has its own editable path + name.
     * Download and Screenshots start with their defaults; the third slot
     * starts empty and is added by the first long-press.
     */
    private fun slotKey(f: Folder) = when (f) {
        Folder.DOWNLOAD -> "slot_download"
        Folder.SCREENSHOTS -> "slot_shots"
        Folder.CUSTOM -> "custom"
    }

    fun slotPath(ctx: Context, f: Folder): String =
        prefs(ctx).getString(slotKey(f) + "_path", null) ?: when (f) {
            Folder.DOWNLOAD -> Folder.DOWNLOAD.dstRel
            Folder.SCREENSHOTS -> Folder.SCREENSHOTS.dstRel
            Folder.CUSTOM -> ""
        }

    fun slotName(ctx: Context, f: Folder): String =
        prefs(ctx).getString(slotKey(f) + "_name", null) ?: when (f) {
            Folder.CUSTOM -> ""
            else -> f.label
        }

    fun setSlot(ctx: Context, f: Folder, relPath: String, name: String) {
        prefs(ctx).edit()
            .putBoolean(slotKey(f) + "_enabled", true)
            .putString(slotKey(f) + "_path", relPath)
            .putString(slotKey(f) + "_name", name)
            .putString("folder", f.name)
            .apply()
    }

    fun customPath(ctx: Context): String = slotPath(ctx, Folder.CUSTOM)
    fun customName(ctx: Context): String = slotName(ctx, Folder.CUSTOM)

    /**
     * Normalize a user-typed folder into a MediaStore relative path with a
     * trailing slash, or null when it is not usable. Accepts "Download/Foo",
     * "/sdcard/DCIM/Foo" and "/storage/emulated/0/DCIM/Foo".
     */
    fun normalizePath(input: String): String? {
        var p = input.trim().replace('\\', '/')
        p = p.replace(Regex("^/storage/emulated/\\d+/"), "")
            .removePrefix("/sdcard/").trim('/')
        if (p.isEmpty() || p.contains("..") || p.contains('\'') || p.contains('"')) return null
        return "$p/"
    }

    fun spec(ctx: Context): Spec {
        val f = currentFolder(ctx)
        val path = slotPath(ctx, f).ifEmpty { Folder.DOWNLOAD.dstRel }
        val name = slotName(ctx, f).ifEmpty { path.trim('/').substringAfterLast('/') }
        // The untouched Screenshots slot also matches DCIM/Screenshots and
        // takes images only; once its path is edited it behaves like any
        // other folder and takes everything.
        val isShots = f == Folder.SCREENSHOTS && path == Folder.SCREENSHOTS.dstRel
        val where = if (isShots) Folder.SCREENSHOTS.srcWhere
                    else "relative_path='${path.replace("'", "''")}'"
        return Spec(name, where, path, isShots)
    }

    fun folderLabel(ctx: Context): String = spec(ctx).label

    /** Load the selected folder + spec before an operation. */
    private fun loadFolder(ctx: Context) {
        otherId(ctx)
        folder = currentFolder(ctx)
        spec = spec(ctx)
    }

    /** How many of the newest files each transfer moves (1..99). */
    fun getCount(ctx: Context): Int = prefs(ctx).getInt("count", 1).coerceIn(1, 99)
    fun setCount(ctx: Context, n: Int) { prefs(ctx).edit().putInt("count", n.coerceIn(1, 99)).apply() }

    private fun pullWhere() = "${spec.srcWhere} AND is_pending=0 AND is_trashed=0"

    /** User id this copy of the app is running in (0 = main). */
    val meId: Int get() = android.os.Process.myUid() / 100000
    private val me: String get() = meId.toString()

    // The other profile's user id: 10 on many phones (Secure Folder), but
    // 11+ on others (work profile etc.), so it is user-selectable.
    @Volatile private var otherIdCache = 10
    fun otherId(ctx: Context): Int =
        prefs(ctx).getInt("other_id", 10).also { otherIdCache = it }
    fun setOtherId(ctx: Context, id: Int, explicit: Boolean = true) {
        otherIdCache = id
        prefs(ctx).edit().putInt("other_id", id)
            .putBoolean("other_id_explicit", explicit).apply()
    }
    fun hasExplicitOtherId(ctx: Context): Boolean =
        prefs(ctx).getBoolean("other_id_explicit", false)
    private val other: String get() = if (meId == 0) otherIdCache.toString() else "0"
    val otherIdValue: Int get() = if (meId == 0) otherIdCache else 0

    val meLabel: String get() = if (meId == 0) "Main (0)" else "Profile ($meId)"
    val otherLabel: String get() = if (meId == 0) "Profile ($other)" else "Main (0)"
    val meStorage: String get() = "/emulated/$meId"
    val otherStorage: String get() = "/emulated/$other"
    val otherName: String get() = if (meId == 0) "other profile" else "Main"

    /** Profiles on this device (id to name) via `pm list users`, or empty. */
    fun detectUsers(): List<Pair<Int, String>> = try {
        val proc = newProcess(arrayOf("pm", "list", "users"), quiet = true)
        val out = proc.inputStream.readBytes().toString(Charsets.UTF_8)
        proc.waitFor()
        Regex("""UserInfo\{(\d+):([^:}]*):""").findAll(out)
            .map { it.groupValues[1].toInt() to it.groupValues[2].trim() }
            .filter { it.first != meId }
            .toList()
    } catch (_: Throwable) { emptyList() }

    /** Receives every command / step as it runs, for the animated result view. */
    @Volatile var onLine: ((String) -> Unit)? = null
    // Synchronized: the parallel before-query emits from its own thread.
    private fun emit(s: String) { synchronized(this) { try { onLine?.invoke(s) } catch (_: Throwable) {} } }

    private val trace = StringBuilder()
    private fun t(s: String) { trace.append("  ").append(s).append('\n') }

    fun ready(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    // ---------------------------------------------------------- daemon service

    // Bump when ConnectorUserService code changes, so a warm daemon from an
    // older build is replaced instead of reused.
    private const val SERVICE_VERSION = 4

    @Volatile private var service: IConnectorService? = null
    @Volatile private var serviceConnection: ServiceConnection? = null
    private val serviceLock = Any()

    private val serviceCallback = object : IConnectorCallback.Stub() {
        override fun onLine(line: String) { emit(line); t(line) }
    }

    private val otherId: Int get() = other.toInt()

    /**
     * The warm daemon user service, binding (and starting) it on first use.
     * Null when Shizuku is not ready or binding fails; callers then use the
     * shell-command path, which stays as the fallback for everything.
     */
    private fun obtainService(ctx: Context): IConnectorService? {
        service?.let { if (it.asBinder().isBinderAlive) return it }
        if (!ready()) return null
        synchronized(serviceLock) {
            service?.let { if (it.asBinder().isBinderAlive) return it }
            val latch = CountDownLatch(1)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    service = IConnectorService.Stub.asInterface(binder)
                    latch.countDown()
                }
                override fun onServiceDisconnected(name: ComponentName?) {
                    service = null
                    latch.countDown()
                }
            }
            val args = Shizuku.UserServiceArgs(
                ComponentName(ctx.packageName, ConnectorUserService::class.java.name)
            ).daemon(true)
                .processNameSuffix("connector")
                .tag("connector")
                .version(SERVICE_VERSION)
                .debuggable(false)
            return try {
                serviceConnection = conn
                Shizuku.bindUserService(args, conn)
                if (!latch.await(6, TimeUnit.SECONDS)) t("daemon bind timed out")
                service?.takeIf { it.asBinder().isBinderAlive }
            } catch (e: Throwable) {
                t("daemon bind failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
        }
    }

    fun lastResult(ctx: Context): String = prefs(ctx).getString("last", "") ?: ""

    private fun rec(ctx: Context, r: Result): Result {
        val sp = prefs(ctx)
        val line = (if (r.ok) "OK: " else "ERROR: ") + r.message
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val entry = "[$stamp] $line\n$trace"
        trace.setLength(0)
        val hist = (entry + "\n" + (sp.getString("history", "") ?: "")).take(12000)
        sp.edit().putString("last", line).putString("history", hist).apply()
        return r
    }

    fun fullLog(ctx: Context): String {
        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Throwable) { "?" }
        val hist = prefs(ctx).getString("history", "") ?: ""
        return "Connector $ver | profile $meId | folder ${folderLabel(ctx)} x${getCount(ctx)} | " +
            "Android SDK ${android.os.Build.VERSION.SDK_INT} | ${android.os.Build.MODEL} | Shizuku ready=${ready()}\n\n" +
            hist.ifEmpty { "(no log yet)" }
    }

    private fun newProcess(cmd: Array<String>, quiet: Boolean = false): Process {
        if (!quiet) {
            val shown = "$ " + cmd.joinToString(" ")
            emit(if (shown.length > 150) shown.take(150) + "\u2026" else shown)
        }
        try {
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
            )
            m.isAccessible = true
            return m.invoke(null, cmd, null, null) as Process
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    /**
     * Hide parts of the status bar while content scrolls under it:
     * 0 = show everything, 1 = hide clock + notification icons (left),
     * 2 = also hide system icons (right: battery, Wi-Fi, data).
     * The flags are system-wide until cleared, so callers must restore
     * mode 0 when leaving. Runs on its own thread; failure is silent
     * (the bar simply stays visible).
     */
    fun setStatusBarMode(mode: Int) {
        if (!ready()) return
        val flags = when (mode) {
            1 -> arrayOf("clock", "notification-icons")
            2 -> arrayOf("clock", "notification-icons", "system-icons")
            else -> arrayOf("none")
        }
        Thread {
            try {
                val p = newProcess(
                    arrayOf("cmd", "statusbar", "send-disable-flag", *flags), quiet = true
                )
                p.inputStream.readBytes()
                p.waitFor()
            } catch (_: Throwable) {
            }
        }.start()
    }

    /**
     * Install an APK silently through the Shizuku shell (`pm install`),
     * streaming the bytes over stdin so the shell never needs file access
     * to the app's cache. Returns null on success, or the pm error line.
     * Updating our own package kills this process at commit time, after
     * all bytes are sent, which is fine.
     */
    fun installApk(file: java.io.File): String? {
        if (!ready()) return "Shizuku is not ready"
        return try {
            val p = newProcess(
                arrayOf("pm", "install", "-r", "--user", me, "-S", file.length().toString()),
                quiet = true
            )
            var err = ""
            val th = Thread {
                err = try { p.errorStream.readBytes().toString(Charsets.UTF_8) } catch (_: Throwable) { "" }
            }.also { it.start() }
            file.inputStream().use { input -> p.outputStream.use { input.copyTo(it) } }
            val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
            p.waitFor()
            th.join()
            if (out.contains("Success")) null
            else short(out + " " + err).ifEmpty { "pm install failed" }
        } catch (e: Throwable) {
            "${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun content(vararg args: String): Out {
        val p = newProcess(arrayOf("content", *args))
        var err = ""
        val th = Thread {
            err = try { p.errorStream.readBytes().toString(Charsets.UTF_8) } catch (_: Throwable) { "" }
        }.also { it.start() }
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        p.waitFor()
        th.join()
        return Out(out, err)
    }

    private fun short(s: String): String = s.trim().lines().take(3).joinToString(" | ").take(220)

    private fun newestId(user: String, where: String): Long? = newestIds(user, where, 1).firstOrNull()

    private fun newestIds(user: String, where: String, n: Int): List<Long> {
        val o = content(
            "query", "--user", user, "--uri", FILES,
            "--projection", "_id", "--where", where, "--sort", "_id DESC"
        )
        return Regex("_id=(\\d+)").findAll(o.out).mapNotNull { it.groupValues[1].toLongOrNull() }.take(n).toList()
    }

    /** One MediaStore row with everything a transfer needs, from a single query. */
    private class Row(val id: Long, val name: String?, val mime: String?)

    /**
     * Newest N rows with id, name and mime in ONE shell process, instead of a
     * separate query per column per file (each `content` call boots a JVM).
     * Rows whose name/mime fail to parse keep nulls and fall back to [column].
     */
    private fun newestRows(user: String, where: String, n: Int): List<Row> {
        val o = content(
            "query", "--user", user, "--uri", FILES,
            "--projection", "_id:_display_name:mime_type",
            "--where", where, "--sort", "_id DESC"
        )
        val rowRe = Regex("""_id=(\d+), _display_name=(.*), mime_type=([^,]*)$""")
        val idRe = Regex("""_id=(\d+)""")
        val rows = ArrayList<Row>()
        for (line in o.out.lineSequence()) {
            val m = rowRe.find(line)
            if (m != null) {
                val mime = m.groupValues[3].trim()
                rows.add(Row(m.groupValues[1].toLong(), m.groupValues[2],
                    if (mime.isEmpty() || mime == "NULL") null else mime))
            } else {
                val id = idRe.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: continue
                rows.add(Row(id, null, null))
            }
            if (rows.size >= n) break
        }
        return rows
    }

    /**
     * Newest row id in the OTHER profile across both transfer folders, fetched
     * on a side thread so it overlaps the source query instead of adding its
     * own serial shell process. A row created afterwards in either folder has
     * a larger id, so this is a safe "before" marker for insert detection.
     */
    private fun startBeforeQuery(): java.util.concurrent.FutureTask<Long> {
        val dst = other
        val task = java.util.concurrent.FutureTask {
            newestId(
                dst,
                "relative_path IN ('Download/','Pictures/Screenshots/'," +
                    "'${spec.dstRel.replace("'", "''")}')"
            ) ?: 0L
        }
        Thread(task).start()
        return task
    }

    private fun column(user: String, id: Long, col: String): String? {
        val o = content(
            "query", "--user", user, "--uri", FILES,
            "--projection", col, "--where", "_id=$id"
        )
        val v = Regex("$col=(.*)").find(o.out)?.groupValues?.get(1)?.trim()
        return if (v.isNullOrEmpty() || v == "NULL") null else v
    }

    private fun describe(ctx: Context, uri: Uri): Pair<String, String> {
        var name: String? = null
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0)
            }
        } catch (_: Throwable) {}
        val n = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file_${System.currentTimeMillis()}"
        val mime = ctx.contentResolver.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substringAfterLast('.', ""))
            ?: "application/octet-stream"
        return n to mime
    }

    private fun summary(done: List<String>, total: Int, firstError: String, where: String): Result =
        if (firstError.isEmpty()) Result(true, "Moved ${done.size} file(s) $where", done)
        else Result(false, "Moved ${done.size}/$total. $firstError", done)

    /**
     * Create a row in the OTHER profile (selected folder) and stream [source] into it.
     * [beforeFuture], when given, already fetched the pre-insert newest id in
     * parallel; the insert attempt that worked last time is tried first.
     */
    private fun sendToOther(
        ctx: Context, name: String, mime: String, source: InputStream?,
        beforeFuture: java.util.concurrent.FutureTask<Long>? = null
    ): Result {
        val dst = other
        if (source == null) return Result(false, "Cannot open source: $name")
        emit("# $name  ($mime)")

        // Screenshots only for images; anything else goes to Download.
        // A custom folder takes everything.
        val toShots = spec.isShots && mime.startsWith("image/")
        val rel = if (spec.isShots && !toShots) Folder.DOWNLOAD.dstRel else spec.dstRel
        val anyWhere = "relative_path='$rel'"
        val before = try { beforeFuture?.get() } catch (_: Throwable) { null }
            ?: newestId(dst, anyWhere) ?: 0L

        var rowId: Long? = null
        var rowUri = ""
        val errors = StringBuilder()
        val allAttempts = when {
            toShots -> listOf(IMAGES to mime, FILES to mime)
            rel == Folder.DOWNLOAD.dstRel -> listOf(
                DOWNLOADS to mime, DOWNLOADS to "application/octet-stream",
                FILES to mime, FILES to "application/octet-stream"
            )
            else -> listOf(
                FILES to mime, FILES to "application/octet-stream",
                DOWNLOADS to mime
            )
        }
        // Each failed attempt costs two shell processes; start with the one
        // that succeeded last time for this folder kind.
        val cacheKey = when { toShots -> "insert_shots"; rel == Folder.DOWNLOAD.dstRel -> "insert_download"; else -> "insert_custom" }
        fun attemptTag(collection: String, m: String) =
            collection + "|" + if (m == "application/octet-stream") "octet" else "mime"
        val cached = prefs(ctx).getString(cacheKey, null)
        val attempts = if (cached == null) allAttempts
            else allAttempts.sortedByDescending { (c, m) -> attemptTag(c, m) == cached }
        for ((collection, m) in attempts) {
            val o = content(
                "insert", "--user", dst, "--uri", collection,
                "--bind", "_display_name:s:$name",
                "--bind", "relative_path:s:$rel",
                "--bind", "mime_type:s:$m"
            )
            val id = newestId(dst, anyWhere)
            t("insert $collection mime=$m -> id=$id (before=$before) err=${short(o.err)} out=${short(o.out)}")
            if (id != null && id > before) {
                rowId = id; rowUri = collection
                prefs(ctx).edit().putString(cacheKey, attemptTag(collection, m)).apply()
                break
            }
            errors.append(short(o.err + " " + o.out)).append(" // ")
        }
        if (rowId == null) return Result(false, "Insert failed for $name in user $dst: $errors")

        val p = newProcess(arrayOf("content", "write", "--user", dst, "--uri", "$rowUri/$rowId"))
        var err = ""
        val te = Thread {
            err = try { p.errorStream.readBytes().toString(Charsets.UTF_8) } catch (_: Throwable) { "" }
        }.also { it.start() }
        val to = Thread { try { p.inputStream.readBytes() } catch (_: Throwable) {} }.also { it.start() }

        var bytes = 0L
        var copyError = ""
        try {
            source.use { i -> p.outputStream.use { o -> bytes = i.copyTo(o) } }
        } catch (e: Throwable) {
            copyError = "${e.javaClass.simpleName}: ${e.message}"
        }
        val code = p.waitFor()
        te.join(); to.join()

        val size = column(dst, rowId, "_size")?.toLongOrNull() ?: -1L
        t("write $rowUri/$rowId exit=$code sent=$bytes stored=$size copyErr=$copyError err=${short(err)}")
        if (copyError.isNotEmpty() || code != 0 || bytes == 0L || (size >= 0 && size != bytes)) {
            content("delete", "--user", dst, "--uri", "$FILES/$rowId")
            return Result(
                false,
                "Write failed for $name (exit=$code, sent=$bytes, stored=$size) $copyError ${short(err)}"
            )
        }
        return Result(true, "$name -> $otherLabel $rel ($bytes bytes)", listOf(name))
    }

    /** Share intent: a content Uri from the sharing app -> other profile. */
    fun push(ctx: Context, uri: Uri): Result {
        loadFolder(ctx)
        return rec(ctx, try {
            val (name, mime) = describe(ctx, uri)
            pushViaService(ctx, uri, name, mime) ?: run {
                val beforeFuture = startBeforeQuery()
                sendToOther(ctx, name, mime, ctx.contentResolver.openInputStream(uri), beforeFuture)
            }
        } catch (e: Throwable) {
            Result(false, "Exception: ${e.javaClass.simpleName}: ${e.message}")
        })
    }

    /** Daemon path for share; null means "unavailable, use shell commands". */
    private fun pushViaService(ctx: Context, uri: Uri, name: String, mime: String): Result? {
        val svc = obtainService(ctx) ?: return null
        val input = ctx.contentResolver.openInputStream(uri) ?: return null
        emit("# daemon service"); t("daemon service (share)")
        val pipe = ParcelFileDescriptor.createPipe()
        val writer = Thread {
            try {
                input.use { i -> FileOutputStream(pipe[1].fileDescriptor).use { o -> i.copyTo(o) } }
            } catch (_: Throwable) {
            } finally {
                try { pipe[1].close() } catch (_: Throwable) {}
            }
        }.also { it.start() }
        val bundle = try {
            svc.sendStream(
                otherId, name, mime, spec.dstRel, spec.isShots,
                pipe[0], serviceCallback
            )
        } catch (e: Throwable) {
            try { pipe[0].close() } catch (_: Throwable) {}
            writer.join(1000)
            return Result(false, "Daemon error: ${e.javaClass.simpleName}: ${e.message}")
        }
        try { pipe[0].close() } catch (_: Throwable) {}
        writer.join(1000)
        return when (bundle.getInt("code")) {
            2 -> {      // nothing was created; shell path can retry safely
                t("daemon unavailable: ${bundle.getString("message")}")
                emit("# daemon unavailable, shell fallback")
                null
            }
            0 -> {
                val toShots = spec.isShots && mime.startsWith("image/")
                val rel = if (spec.isShots && !toShots) Folder.DOWNLOAD.dstRel else spec.dstRel
                Result(true, "$name -> $otherLabel $rel", listOf(name))
            }
            else -> Result(false, bundle.getString("message") ?: "Daemon error")
        }
    }

    /** Newest N files of THIS profile's selected folder -> other profile (moved). */
    fun pushNewest(ctx: Context): Result {
        loadFolder(ctx)
        val n = getCount(ctx)
        return rec(ctx, try { doPushMany(ctx, n) } catch (e: Throwable) {
            Result(false, "Exception: ${e.javaClass.simpleName}: ${e.message}")
        })
    }

    private fun doPushMany(ctx: Context, n: Int): Result {
        obtainService(ctx)?.let { svc ->
            emit("# daemon service"); t("daemon service (push)")
            val bundle = try {
                svc.moveNewest(
                    meId, otherId, pullWhere(), spec.dstRel, spec.isShots, n, serviceCallback
                )
            } catch (e: Throwable) {
                return Result(false, "Daemon error: ${e.javaClass.simpleName}: ${e.message}")
            }
            when (bundle.getInt("code")) {
                2 -> {      // unavailable before any change: shell path below
                    t("daemon unavailable: ${bundle.getString("message")}")
                    emit("# daemon unavailable, shell fallback")
                }
                3 -> return Result(false, "No files in this profile's ${spec.label}")
                else -> return summary(
                    bundle.getStringArrayList("names") ?: arrayListOf(),
                    bundle.getInt("total", n),
                    bundle.getString("message") ?: "",
                    "-> $otherLabel ${spec.label}"
                )
            }
        }
        val beforeFuture = startBeforeQuery()   // overlaps the source query below
        val rows = newestRows(me, pullWhere(), n)
        if (rows.isEmpty()) return Result(false, "No files in this profile's ${spec.label}")
        val done = ArrayList<String>()
        var firstError = ""
        var first = true
        for (row in rows.reversed()) {          // oldest of the N first, so the order is kept
            val r = pushOne(ctx, row, if (first) beforeFuture else null)
            first = false
            if (r.ok) done.addAll(r.names) else if (firstError.isEmpty()) firstError = r.message
        }
        return summary(done, rows.size, firstError, "-> $otherLabel ${spec.label}")
    }

    private fun pushOne(
        ctx: Context, row: Row,
        beforeFuture: java.util.concurrent.FutureTask<Long>? = null
    ): Result {
        val name = row.name ?: column(me, row.id, "_display_name") ?: "file_${row.id}"
        val mime = row.mime ?: column(me, row.id, "mime_type") ?: "application/octet-stream"
        val sp = newProcess(arrayOf("content", "read", "--user", me, "--uri", "$FILES/${row.id}"))
        val se = Thread { try { sp.errorStream.readBytes() } catch (_: Throwable) {} }.also { it.start() }
        val r = sendToOther(ctx, name, mime, sp.inputStream, beforeFuture)
        sp.waitFor(); se.join()
        if (r.ok) content("delete", "--user", me, "--uri", "$FILES/${row.id}")
        return r
    }

    /** Newest N files of the OTHER profile's selected folder -> this profile (moved). */
    fun pull(ctx: Context): Result {
        loadFolder(ctx)
        val n = getCount(ctx)
        return rec(ctx, try { doPullMany(ctx, n) } catch (e: Throwable) {
            Result(false, "Exception: ${e.javaClass.simpleName}: ${e.message}")
        })
    }

    private fun doPullMany(ctx: Context, n: Int): Result {
        var svc = obtainService(ctx)
        val rows = if (svc != null) {
            val bundle = try {
                svc.newestRows(otherId, pullWhere(), n)
            } catch (_: Throwable) {
                null
            }
            if (bundle == null || bundle.getInt("code") == 2) {
                t("daemon unavailable: ${bundle?.getString("message")}")
                emit("# daemon unavailable, shell fallback")
                svc = null                          // shell fallback for everything
                newestRows(other, pullWhere(), n)
            } else {
                emit("# daemon service"); t("daemon service (pull)")
                val ids = bundle.getLongArray("ids") ?: longArrayOf()
                val names = bundle.getStringArray("names") ?: arrayOf()
                val mimes = bundle.getStringArray("mimes") ?: arrayOf()
                ids.indices.map { i -> Row(ids[i], names.getOrNull(i), mimes.getOrNull(i)) }
            }
        } else {
            newestRows(other, pullWhere(), n)
        }
        if (rows.isEmpty()) return Result(false, "No files in $otherLabel ${spec.label}")
        val done = ArrayList<String>()
        var firstError = ""
        for (row in rows.reversed()) {
            val r = pullOne(ctx, row, svc)
            if (r.ok) done.addAll(r.names) else if (firstError.isEmpty()) firstError = r.message
        }
        return summary(done, rows.size, firstError, "<- $otherLabel ${spec.label}")
    }

    private fun pullOne(ctx: Context, row: Row, svc: IConnectorService? = null): Result {
        val src = other
        val id = row.id
        val name = row.name ?: column(src, id, "_display_name") ?: "file_$id"
        val mime = row.mime ?: column(src, id, "mime_type") ?: "application/octet-stream"
        t("pull from user $src id=$id name=$name mime=$mime")
        emit("# $name  ($mime)")

        val toShots = spec.isShots && mime.startsWith("image/")
        val rel = when {
            toShots -> "Pictures/Screenshots"
            spec.isShots -> "Download"
            else -> spec.dstRel.trim('/')
        }
        val collection = when {
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            rel == "Download" -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else -> MediaStore.Files.getContentUri("external")
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        // Daemon path: open the source through the service before creating
        // anything locally, so a failure here leaves no partial file.
        val svcPfd = if (svc != null) {
            try { svc.openRead(otherId, id) } catch (_: Throwable) { null }
                ?: return Result(false, "Read failed: $name")
        } else null

        val dst = ctx.contentResolver.insert(collection, values)
            ?: run {
                try { svcPfd?.close() } catch (_: Throwable) {}
                return Result(false, "Cannot create file in $rel")
            }
        emit("$ write /storage/emulated/$me/$rel/$name")

        var ok = false
        if (svcPfd != null) {
            try {
                ctx.contentResolver.openOutputStream(dst)?.use { outs ->
                    FileInputStream(svcPfd.fileDescriptor).use { it.copyTo(outs) }
                }
                ok = true
            } catch (_: Throwable) {
            } finally {
                try { svcPfd.close() } catch (_: Throwable) {}
            }
        } else {
            val p = newProcess(arrayOf("content", "read", "--user", src, "--uri", "$FILES/$id"))
            val te = Thread { try { p.errorStream.readBytes() } catch (_: Throwable) {} }.also { it.start() }
            try {
                ctx.contentResolver.openOutputStream(dst)?.use { outs -> p.inputStream.copyTo(outs) }
                ok = p.waitFor() == 0
            } catch (_: Throwable) {
                p.destroy()
            }
            te.join()
        }
        if (!ok) {
            ctx.contentResolver.delete(dst, null, null)
            return Result(false, "Read failed: $name")
        }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        ctx.contentResolver.update(dst, done, null, null)
        val deleted = if (svc != null) {
            try { svc.deleteRow(otherId, id) } catch (_: Throwable) { false }
        } else false
        if (!deleted) content("delete", "--user", src, "--uri", "$FILES/$id")
        return Result(true, "$name <- $otherLabel $rel", listOf(name))
    }
}
