package com.richomeless.connector

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import rikka.shizuku.Shizuku
import java.lang.reflect.InvocationTargetException

/** Moves files between main Download (user 0) and Secure Folder Download (user 10) via Shizuku. */
object Bridge {
    private const val USER = "10"
    private const val FILES = "content://media/external/file"
    private const val DOWNLOADS = "content://media/external/downloads"
    private const val PULL_WHERE = "relative_path='Download/' AND is_pending=0 AND is_trashed=0"
    private const val ANY_WHERE = "relative_path='Download/'"

    class Result(val ok: Boolean, val message: String)
    private class Out(val out: String, val err: String)

    fun ready(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun lastResult(ctx: Context): String =
        ctx.getSharedPreferences("log", Context.MODE_PRIVATE).getString("last", "") ?: ""

    private fun rec(ctx: Context, r: Result): Result {
        ctx.getSharedPreferences("log", Context.MODE_PRIVATE).edit()
            .putString("last", (if (r.ok) "OK: " else "ERROR: ") + r.message).apply()
        return r
    }

    private fun newProcess(cmd: Array<String>): Process {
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

    private fun content(vararg args: String): Out {
        val p = newProcess(arrayOf("content", *args))
        var err = ""
        val t = Thread {
            err = try { p.errorStream.readBytes().toString(Charsets.UTF_8) } catch (_: Throwable) { "" }
        }.also { it.start() }
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        p.waitFor()
        t.join()
        return Out(out, err)
    }

    private fun short(s: String): String = s.trim().lines().take(3).joinToString(" | ").take(220)

    private fun newestId(where: String): Long? {
        val o = content(
            "query", "--user", USER, "--uri", FILES,
            "--projection", "_id", "--where", where, "--sort", "_id DESC"
        )
        return Regex("_id=(\\d+)").find(o.out)?.groupValues?.get(1)?.toLongOrNull()
    }

    private fun column(id: Long, col: String): String? {
        val o = content(
            "query", "--user", USER, "--uri", FILES,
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

    /** Main -> Secure Folder Download. */
    fun push(ctx: Context, uri: Uri): Result = rec(ctx, try { doPush(ctx, uri) } catch (e: Throwable) {
        Result(false, "Exception: ${e.javaClass.simpleName}: ${e.message}")
    })

    private fun doPush(ctx: Context, uri: Uri): Result {
        val (name, mime) = describe(ctx, uri)
        val before = newestId(ANY_WHERE) ?: 0L

        // Try the Downloads collection first, then the generic Files collection.
        var rowId: Long? = null
        var rowUri = ""
        val errors = StringBuilder()
        val attempts = listOf(
            DOWNLOADS to mime, DOWNLOADS to "application/octet-stream",
            FILES to mime, FILES to "application/octet-stream"
        )
        for ((collection, m) in attempts) {
            val o = content(
                "insert", "--user", USER, "--uri", collection,
                "--bind", "_display_name:s:$name",
                "--bind", "relative_path:s:Download/",
                "--bind", "mime_type:s:$m"
            )
            val id = newestId(ANY_WHERE)
            if (id != null && id > before) { rowId = id; rowUri = collection; break }
            errors.append(short(o.err + " " + o.out)).append(" // ")
        }
        if (rowId == null) return Result(false, "Insert failed for $name: $errors")

        val target = "$rowUri/$rowId"
        val p = newProcess(arrayOf("content", "write", "--user", USER, "--uri", target))
        var err = ""
        val te = Thread {
            err = try { p.errorStream.readBytes().toString(Charsets.UTF_8) } catch (_: Throwable) { "" }
        }.also { it.start() }
        val to = Thread { try { p.inputStream.readBytes() } catch (_: Throwable) {} }.also { it.start() }

        var bytes = 0L
        var copyError = ""
        try {
            val ins = ctx.contentResolver.openInputStream(uri)
            if (ins == null) copyError = "cannot open source"
            else ins.use { i -> p.outputStream.use { o -> bytes = i.copyTo(o) } }
        } catch (e: Throwable) {
            copyError = "${e.javaClass.simpleName}: ${e.message}"
        }
        val code = p.waitFor()
        te.join(); to.join()

        val size = column(rowId, "_size")?.toLongOrNull() ?: -1L
        if (copyError.isNotEmpty() || code != 0 || (size >= 0 && size != bytes)) {
            content("delete", "--user", USER, "--uri", "$FILES/$rowId")
            return Result(
                false,
                "Write failed for $name (exit=$code, sent=$bytes, stored=$size) $copyError ${short(err)}"
            )
        }
        return Result(true, "$name -> Secure Folder Download ($bytes bytes)")
    }

    /** Secure Folder Download (newest file) -> main Download. */
    fun pull(ctx: Context): Result = rec(ctx, try { doPull(ctx) } catch (e: Throwable) {
        Result(false, "Exception: ${e.javaClass.simpleName}: ${e.message}")
    })

    private fun doPull(ctx: Context): Result {
        val id = newestId(PULL_WHERE) ?: return Result(false, "No files in Secure Folder Download")
        val name = column(id, "_display_name") ?: "file_$id"
        val mime = column(id, "mime_type") ?: "application/octet-stream"

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val dst = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return Result(false, "Cannot create file in Download")

        val p = newProcess(arrayOf("content", "read", "--user", USER, "--uri", "$FILES/$id"))
        val te = Thread { try { p.errorStream.readBytes() } catch (_: Throwable) {} }.also { it.start() }
        var ok = false
        try {
            ctx.contentResolver.openOutputStream(dst)?.use { outs -> p.inputStream.copyTo(outs) }
            ok = p.waitFor() == 0
        } catch (_: Throwable) {
            p.destroy()
        }
        te.join()
        if (!ok) {
            ctx.contentResolver.delete(dst, null, null)
            return Result(false, "Read failed: $name")
        }
        val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        ctx.contentResolver.update(dst, done, null, null)
        content("delete", "--user", USER, "--uri", "$FILES/$id")
        return Result(true, "$name <- Secure Folder Download")
    }
}
