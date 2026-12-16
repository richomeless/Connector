package com.richomeless.connector

import android.content.AttributionSource
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import java.lang.reflect.InvocationTargetException

/**
 * Daemon user service: runs in its own process with shell identity (via
 * Shizuku) and stays warm between transfers, so a whole move is a handful of
 * in-process MediaStore calls instead of 6-10 `content` shell commands, each
 * booting a JVM. Idle it holds only RAM: no threads polling, no wakelock.
 *
 * A user-service process is not a valid app process, so
 * Context.getContentResolver does not work here. Like the `content` shell
 * command itself, this talks to each user's MediaProvider directly through
 * its IContentProvider binder, obtained from ActivityManager.
 *
 * Every operation that can fail before changing anything reports code=2
 * ("unavailable") so the app can fall back to the shell-command path in
 * [Bridge]. Once a destination row exists, failures clean it up and report
 * code=1 instead, so a fallback can never double-move a file.
 */
class ConnectorUserService(private val context: Context) : IConnectorService.Stub() {

    private val lock = Any()
    private val providers = HashMap<Int, Any>()   // user -> IContentProvider

    private class Row(val id: Long, val name: String, val mime: String)

    private val attribution: AttributionSource =
        AttributionSource.Builder(Process.myUid())
            .setPackageName("com.android.shell")
            .build()

    override fun destroy() {
        System.exit(0)
    }

    // ------------------------------------------------------- provider access

    /** The IContentProvider binder of [user]'s MediaProvider, cached. */
    private fun providerFor(user: Int): Any {
        synchronized(providers) {
            providers[user]?.let { return it }
            val am = Class.forName("android.app.ActivityManager")
                .getMethod("getService").invoke(null)
                ?: throw IllegalStateException("no ActivityManager")
            val holder = am.javaClass.getMethod(
                "getContentProviderExternal",
                String::class.java, Int::class.javaPrimitiveType,
                IBinder::class.java, String::class.java
            ).invoke(am, "media", user, null, "media")
                ?: throw IllegalStateException("no media provider for user $user")
            val provider = holder.javaClass.getField("provider").get(holder)
                ?: throw IllegalStateException("media provider binder is null")
            providers[user] = provider
            return provider
        }
    }

    /** Reflective IContentProvider call, matched by name and arity. */
    private fun call(provider: Any, name: String, vararg args: Any?): Any? {
        val method = provider.javaClass.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == args.size
        } ?: throw NoSuchMethodException("$name/${args.size}")
        return try {
            method.invoke(provider, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    private fun uri(path: String): Uri = Uri.parse("content://media/$path")

    private fun queryRows(user: Int, where: String, count: Int): List<Row> {
        val provider = providerFor(user)
        val extras = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "_id DESC")
        }
        val cursor = call(
            provider, "query", attribution, uri(FILES),
            arrayOf("_id", "_display_name", "mime_type"), extras, null
        ) as? android.database.Cursor ?: throw IllegalStateException("query returned no cursor")
        val rows = ArrayList<Row>()
        cursor.use { c ->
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

    private fun insert(user: Int, collection: String, values: ContentValues): Uri? =
        call(providerFor(user), "insert", attribution, uri(collection), values, null) as? Uri

    private fun delete(user: Int, rowUri: Uri): Boolean =
        (call(providerFor(user), "delete", attribution, rowUri, Bundle()) as? Int ?: 0) > 0

    private fun openFile(user: Int, rowUri: Uri, mode: String): ParcelFileDescriptor {
        val provider = providerFor(user)
        // openFile arity grew across Android versions; fill by parameter type.
        val method = provider.javaClass.methods.firstOrNull { it.name == "openFile" }
            ?: throw NoSuchMethodException("openFile")
        val args = method.parameterTypes.map { type ->
            when {
                type == AttributionSource::class.java -> attribution
                type == Uri::class.java -> rowUri
                type == String::class.java -> mode
                else -> null
            }
        }.toTypedArray()
        val pfd = try {
            method.invoke(provider, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
        return pfd as? ParcelFileDescriptor
            ?: throw IllegalStateException("openFile returned no descriptor")
    }

    /** Actual bytes on disk for a row, via fstat on a read descriptor. */
    private fun actualSize(user: Int, rowUri: Uri): Long = try {
        openFile(user, rowUri, "r").use { it.statSize }
    } catch (_: Throwable) {
        -1L
    }

    // ------------------------------------------------------------------ rows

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
        openFile(user, uri("$FILES/$id"), "r")
    } catch (_: Throwable) {
        null
    }

    override fun deleteRow(user: Int, id: Long): Boolean = try {
        delete(user, uri("$FILES/$id"))
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------------------ move

    override fun moveNewest(
        srcUser: Int, dstUser: Int, srcWhere: String,
        dstRel: String, isShots: Boolean,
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
            val error = moveOne(srcUser, dstUser, row, dstRel, isShots, callback)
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
        dstRel: String, isShots: Boolean,
        callback: IConnectorCallback?
    ): String? {
        emit(callback, "# ${row.name}  (${row.mime})")
        val srcPfd = try {
            openFile(srcUser, uri("$FILES/${row.id}"), "r")
        } catch (e: Throwable) {
            null
        } ?: return "Cannot open source: ${row.name}"
        val dstUri = insertRow(dstUser, row.name, row.mime, dstRel, isShots, callback)
            ?: run {
                try { srcPfd.close() } catch (_: Throwable) {}
                return "Insert failed for ${row.name} in user $dstUser"
            }
        val error = streamInto(dstUser, dstUri, row.name) { out ->
            ParcelFileDescriptor.AutoCloseInputStream(srcPfd).use { it.copyTo(out) }
        }
        if (error != null) return error
        deleteRow(srcUser, row.id)
        return null
    }

    override fun sendStream(
        dstUser: Int, name: String, mime: String,
        dstRel: String, isShots: Boolean,
        input: ParcelFileDescriptor, callback: IConnectorCallback?
    ): Bundle = synchronized(lock) {
        emit(callback, "# $name  ($mime)")
        val dstUri = insertRow(dstUser, name, mime, dstRel, isShots, callback)
            ?: return unavailable(null)   // input untouched: app may fall back
        val error = streamInto(dstUser, dstUri, name) { out ->
            ParcelFileDescriptor.AutoCloseInputStream(input).use { it.copyTo(out) }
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
        dstRel: String, isShots: Boolean,
        callback: IConnectorCallback?
    ): Uri? {
        // Screenshots takes images only; anything else falls back to Download.
        // A custom folder takes everything, via the Files collection first.
        val toShots = isShots && mime.startsWith("image/")
        val rel = if (isShots && !toShots) "Download/" else dstRel
        val attempts = when {
            toShots -> listOf(IMAGES to mime, FILES to mime)
            rel == "Download/" -> listOf(
                DOWNLOADS to mime, DOWNLOADS to "application/octet-stream",
                FILES to mime, FILES to "application/octet-stream"
            )
            else -> listOf(
                FILES to mime, FILES to "application/octet-stream",
                DOWNLOADS to mime
            )
        }
        for ((collection, m) in attempts) {
            emit(callback, "$ insert content://media/$collection --user $dstUser")
            try {
                val values = ContentValues().apply {
                    put("_display_name", name)
                    put("relative_path", rel)
                    put("mime_type", m)
                    put("is_pending", 1)
                }
                insert(dstUser, collection, values)?.let { return it }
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
        var bytes = 0L
        var failure: String? = null
        try {
            val pfd = openFile(dstUser, dstUri, "w")
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { bytes = copy(it) }
        } catch (e: Throwable) {
            failure = "${e.javaClass.simpleName}: ${e.message}"
        }
        // The _size column lags behind the write (the shell path never saw
        // this because its verify query ran a JVM-boot later), so measure
        // the file itself through a fresh descriptor.
        val size = actualSize(dstUser, dstUri)
        if (failure == null && bytes > 0 && (size < 0 || size == bytes)) {
            try {
                val publish = ContentValues().apply { put("is_pending", 0) }
                call(providerFor(dstUser), "update", attribution, dstUri, publish, Bundle())
            } catch (_: Throwable) {
            }
            return null
        }
        try { delete(dstUser, dstUri) } catch (_: Throwable) {}
        return "Write failed for $name (sent=$bytes, stored=$size) ${failure ?: ""}".trim()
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
