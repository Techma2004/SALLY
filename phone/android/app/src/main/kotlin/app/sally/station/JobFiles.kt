package app.sally.station

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import app.sally.core.Media
import java.io.File
import java.io.FileNotFoundException

/**
 * Lends one of a job's files to the app you open it with, to read and nothing
 * else. Android lets an app in only for the file you sent it.
 */
class JobFiles : ContentProvider() {
    override fun onCreate() = true

    private fun find(uri: Uri): Pair<File, String> {
        val parts = uri.pathSegments
        val number = parts.getOrNull(1)?.toIntOrNull()
        val app = context!!.applicationContext as SallyApp
        return number?.let { runCatching { app.phone.jobs.file(parts[0], it) }.getOrNull() } ?: throw FileNotFoundException()
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Sally's files are read only.")
        return ParcelFileDescriptor.open(find(uri).first, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val (file, name) = find(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) name else if (it == OpenableColumns.SIZE) file.length() else null })
        }
    }

    override fun getType(uri: Uri): String? = runCatching { type(find(uri).second) }.getOrNull()

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    companion object {
        fun address(job: String, number: Int): Uri =
            Uri.Builder().scheme("content").authority("app.sally.station.files").appendPath(job).appendPath(number.toString()).build()

        fun type(name: String): String = Media.type(name)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
    }
}
