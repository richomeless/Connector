package com.richomeless.connector

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.UserHandle
import java.io.FileInputStream

/**
 * Daemon user service: runs in its own process with shell identity (via
 * Shizuku) and stays warm between transfers, so a whole move is a handful of
 * in-process MediaStore calls instead of 6-10 `content` shell commands, each
 * booting a JVM. Idle it holds only RAM: no threads polling, no wakelock.
 *
 * Every operation that can fail before changing anything reports code=2
 * ("unavailable") so the app can fall back to the shell-command path in
 * [Bridge]. Once a destination row exists, failures clean it up and report
 * code=1 instead, so a fallback can never double-move a file.
 */
class ConnectorUserService(private val context: Context) : IConnectorService.Stub() {

    private val lock = Any()
    private val resolvers = HashMap<Int, UserResolver>()

    /** A resolver bound to one Android user, plus how to build its URIs. */
    private class UserResolver(
        val resolver: ContentResolver,
        val user: Int,
        val prefixAuthority: Boolean
    ) {
        fun uri(path: String): Uri =
            Uri.parse(if (prefixAuthority) "content://$user@media/$path" else "content://media/$path")
    }

    private class Row(val id: Long, val name: String, val mime: String)

    override fun destroy() {
        System.exit(0)
    }

    // ------------------------------------------------------------------ users

    /**
     * Resolver for [user]'s MediaStore. Preferred: a package context created
     * as that user (hidden API, reachable from the shell-identity process).
     * Fallback: the `userId@authority` URI form on the base resolver. Each
     * candidate is probed with an empty query once and then cached.
     */
    private fun resolverFor(user: Int): UserResolver {
        synchronized(resolvers) {
            resolvers[user]?.let { return it }
            val candidates = ArrayList<UserResolver>()
            try {
                val m = context.javaClass.getMethod(
                    "createPackageContextAsUser",
                    String::class.java, Int::class.javaPrimitiveType, UserHandle::class.java
                )
                // UserHandle.of is a hidden API too; reach it reflectively.
                val handle = UserHandle::class.java
                    .getMethod("of", Int::class.javaPrimitiveType)
                    .invoke(null, user)
                val ctx = m.invoke(context, "android", 0, handle) as Context
                candidates.add(UserResolver(ctx.contentResolver, user, false))
            } catch (_: Throwable) {
            }
            candidates.add(UserResolver(context.contentResolver, user, true))
            val chosen = candidates.firstOrNull { probe(it) } ?: candidates.last()
            resolvers[user] = chosen
            return chosen
        }
    }

    private fun probe(r: UserResolver): Boolean = try {
        r.resolver.query(r.uri(FILES), arrayOf("_id"), "1=0", null, null)?.close()
        true
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------------------ rows

    private fun queryRows(user: Int, where: String, count: Int): List<Row> {
        val r = resolverFor(user)
        val rows = ArrayList<Row>()
        r.resolver.query(
            r.uri(FILES), arrayOf("_id", "_display_name", "mime_type"),
            where, null, "_id DESC"
        )?.use { c ->
            while (c.moveToNext() && rows.size < count) {
                val id = c.getLong(0)
                rows.add(
                    Row(
                        id,
                        c.getString(1) ?: "file_$id",
                        c.getString(2) ?: "application/octet-stream"
                    )
                )
            }
        }
        return rows
    }

    override fun newestRows(user: Int, where: String, count: Int): Bundle {
        return try {
            val rows = queryRows(user, where, count)
            Bundle().apply {
                putInt("code", 0)
                putLongArray("ids", rows.map { it.id }.toLongArray())
                putStringArray("names", rows.map { it.name }.toTypedArray())
                putStringArray("mimes", rows.map { it.mime }.toTypedArray())
            }
        } catch (e: Throwable) {
            unavailable(e)
        }
    }

    override fun openRead(user: Int, id: Long): ParcelFileDescriptor? = try {
        val r = resolverFor(user)
        r.resolver.openFileDescriptor(r.uri("$FILES/$id"), "r")
    } catch (_: Throwable) {
        null
    }

    override fun deleteRow(user: Int, id: Long): Boolean = try {
        val r = resolverFor(user)
        r.resolver.delete(r.uri("$FILES/$id"), null, null) > 0
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------------------ move

    override fun moveNewest(
        srcUser: Int, dstUser: Int, srcWhere: String,
        downloadRel: String, shotsRel: String, folderIsShots: Boolean,
        count: Int, callback: IConnectorCallback?
    ): Bundle = synchronized(lock) {
        val rows = try {
            queryRows(srcUser, srcWhere, count)
        } catch (e: Throwable) {
            return unavailable(e)   // nothing changed yet: app may fall back
        }
        if (rows.isEmpty()) return Bundle().apply { putInt("code", 3) }
        val names = ArrayList<String>()
        var firstError = ""
        for (row in rows.reversed()) {          // oldest of the N first, keep order
            val error = moveOne(srcUser, dstUser, row, downloadRel, shotsRel, folderIsShots, callback)
            if (error == null) names.add(row.name)
            else if (firstError.isEmpty()) firstError = error
        }
        Bundle().apply {
            putInt("total", rows.size)
            putInt("code", if (firstError.isEmpty()) 0 else 1)
            putString("message", firstError)
            putStringArrayList("names", names)
        }
    }

    /** Returns null on success, or an error message. Source is deleted last. */
    private fun moveOne(
        srcUser: Int, dstUser: Int, row: Row,
        downloadRel: String, shotsRel: String, folderIsShots: Boolean,
        callback: IConnectorCallback?
    ): String? {
        emit(callback, "# ${row.name}  (${row.mime})")
        val src = resolverFor(srcUser)
        val input = try {
            src.resolver.openInputStream(src.uri("$FILES/${row.id}"))
        } catch (e: Throwable) {
            null
        } ?: return "Cannot open source: ${row.name}"
        val dstUri = insertRow(dstUser, row.name, row.mime, downloadRel, shotsRel, folderIsShots, callback)
            ?: run { input.close(); return "Insert failed for ${row.name} in user $dstUser" }
        val error = streamInto(dstUser, dstUri, row.name) { out -> input.use { it.copyTo(out) } }
        if (error != null) return error
        deleteRow(srcUser, row.id)
        return null
    }

    override fun sendStream(
        dstUser: Int, name: String, mime: String,
        downloadRel: String, shotsRel: String, folderIsShots: Boolean,
        input: ParcelFileDescriptor, callback: IConnectorCallback?
    ): Bundle = synchronized(lock) {
        emit(callback, "# $name  ($mime)")
        val dstUri = insertRow(dstUser, name, mime, downloadRel, shotsRel, folderIsShots, callback)
            ?: return unavailable(null)   // input untouched: app may fall back
        val error = streamInto(dstUser, dstUri, name) { out ->
            FileInputStream(input.fileDescriptor).use { it.copyTo(out) }
        }
        try { input.close() } catch (_: Throwable) {}
        Bundle().apply {
            putInt("code", if (error == null) 0 else 1)
            putString("message", error ?: "")
            putStringArrayList("names", if (error == null) arrayListOf(name) else arrayListOf())
        }
    }

    /** Create the destination row, trying the same collections as the shell path. */
    private fun insertRow(
        dstUser: Int, name: String, mime: String,
        downloadRel: String, shotsRel: String, folderIsShots: Boolean,
        callback: IConnectorCallback?
    ): Uri? {
        val toShots = folderIsShots && mime.startsWith("image/")
        val rel = if (toShots) shotsRel else downloadRel
        val attempts = if (toShots) listOf(IMAGES to mime, FILES to mime) else listOf(
            DOWNLOADS to mime, DOWNLOADS to "application/octet-stream",
            FILES to mime, FILES to "application/octet-stream"
        )
        val dst = resolverFor(dstUser)
        for ((collection, m) in attempts) {
            emit(callback, "$ insert content://media/$collection --user $dstUser")
            try {
                val values = ContentValues().apply {
                    put("_display_name", name)
                    put("relative_path", rel)
                    put("mime_type", m)
                }
                dst.resolver.insert(dst.uri(collection), values)?.let { return it }
            } catch (_: Throwable) {
                // try the next collection/mime combination
            }
        }
        return null
    }

    /**
     * Copy into an already-created row and verify the stored size. On any
     * failure the partial row is removed and an error returned; the source
     * is never touched here.
     */
    private fun streamInto(
        dstUser: Int, dstUri: Uri, name: String,
        copy: (java.io.OutputStream) -> Long
    ): String? {
        val dst = resolverFor(dstUser)
        var bytes = 0L
        var failure: String? = null
        try {
            val out = dst.resolver.openOutputStream(dstUri)
                ?: throw IllegalStateException("no output stream")
            out.use { bytes = copy(it) }
        } catch (e: Throwable) {
            failure = "${e.javaClass.simpleName}: ${e.message}"
        }
        val size = try {
            dst.resolver.query(dstUri, arrayOf("_size"), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else -1L
            } ?: -1L
        } catch (_: Throwable) {
            -1L
        }
        if (failure != null || bytes == 0L || (size >= 0 && size != bytes)) {
            try { dst.resolver.delete(dstUri, null, null) } catch (_: Throwable) {}
            return "Write failed for $name (sent=$bytes, stored=$size) ${failure ?: ""}".trim()
        }
        return null
    }

    // ------------------------------------------------------------------ misc

    private fun emit(callback: IConnectorCallback?, line: String) {
        try { callback?.onLine(line) } catch (_: Throwable) {}
    }

    private fun unavailable(e: Throwable?): Bundle = Bundle().apply {
        putInt("code", 2)
        putString("message", e?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "")
    }

    private companion object {
        const val FILES = "external/file"
        const val DOWNLOADS = "external/downloads"
        const val IMAGES = "external/images/media"
    }
}
