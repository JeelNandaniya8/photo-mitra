package org.jeelunbound.photofriends.sharing

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException

/** Android enforces the explicit URI grant before invoking the non-exported provider. */
class NativeShareSnapshotProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        NativeShareSnapshots.sweepLater(requireNotNull(context))
        return true
    }

    private fun item(uri: Uri) = NativeShareSnapshots.item(requireNotNull(context), uri)
    override fun getType(uri: Uri): String? {
        val owner = requireNotNull(context)
        if (Binder.getCallingUid() != Process.myUid() && owner.checkUriPermission(
                uri, Binder.getCallingPid(), Binder.getCallingUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
            ) != PackageManager.PERMISSION_GRANTED) return null
        return item(uri)?.mime
    }
    override fun getTypeAnonymous(uri: Uri): String? = null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        val file = item(uri)?.file ?: throw FileNotFoundException("Photo unavailable")
        return try { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
        catch (_: FileNotFoundException) { throw FileNotFoundException("Photo unavailable") }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val item = item(uri) ?: return null
        val supported = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val columns = (projection ?: supported).filter { it in supported }.toTypedArray()
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(item.mime) ?: "img"
        val values = Array<Any>(columns.size) { index ->
            if (columns[index] == OpenableColumns.SIZE) item.file.length() else "photo-${item.file.name}.$extension"
        }
        return MatrixCursor(columns, 1).apply { addRow(values) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
