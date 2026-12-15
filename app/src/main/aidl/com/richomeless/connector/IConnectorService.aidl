package com.richomeless.connector;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import com.richomeless.connector.IConnectorCallback;

/**
 * Daemon user service running with shell identity via Shizuku. It performs
 * whole transfers inside one warm process instead of booting a JVM per
 * `content` shell command.
 *
 * Result bundles carry: "code" (0 ok, 1 error, 2 unavailable-before-any-change,
 * so the app may fall back to shell commands), "message", "names".
 */
interface IConnectorService {
    void destroy() = 16777114;

    /** Newest rows of a user: bundle with ids/names/mimes arrays, or code=2. */
    Bundle newestRows(int user, String where, int count) = 1;

    /** Move newest [count] files srcUser -> dstUser entirely inside the service. */
    Bundle moveNewest(int srcUser, int dstUser, String srcWhere,
                      String downloadRel, String shotsRel, boolean folderIsShots,
                      int count, IConnectorCallback callback) = 2;

    /** Stream [input] into a new row in dstUser (share intent path). */
    Bundle sendStream(int dstUser, String name, String mime,
                      String downloadRel, String shotsRel, boolean folderIsShots,
                      in ParcelFileDescriptor input, IConnectorCallback callback) = 3;

    /** Open a row of another user for reading; null when unavailable. */
    ParcelFileDescriptor openRead(int user, long id) = 4;

    /** Delete a row of another user. */
    boolean deleteRow(int user, long id) = 5;
}
