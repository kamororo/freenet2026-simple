package com.renamer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * v1.26 (item 1) — a minimal read-only content provider that
 * serves ONLY the downloaded update APKs in filesDir/update/ to
 * the package installer (no androidx FileProvider in this app).
 * Not exported; access is granted per-intent with
 * FLAG_GRANT_READ_URI_PERMISSION. Its authority is this app's
 * own ("com.renamer.simplevpn.apkprovider"), so it never
 * collides with FreeNet's provider when both are installed.
 */
class ApkProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.renamer.simplevpn.apkprovider"
        private const val SEGMENT = "update"

        fun uriFor(ctx: Context, file: File): Uri? = try {
            val dir = File(ctx.filesDir, UpdateCheckPure.UPDATE_DIR_NAME).canonicalFile
            val f = file.canonicalFile
            if (f.parentFile != dir) null
            else Uri.parse("content://$AUTHORITY/$SEGMENT/${Uri.encode(f.name)}")
        } catch (_: Exception) { null }
    }

    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File {
        val seg = uri.pathSegments
        if (seg.size != 2 || seg[0] != SEGMENT) throw FileNotFoundException("bad uri")
        val name = seg[1]
        if (name.isBlank() || name.contains('/') || name.contains("..") || !name.endsWith(".apk")) {
            throw FileNotFoundException("bad name")
        }
        val ctx = context ?: throw FileNotFoundException("no context")
        val dir = File(ctx.filesDir, UpdateCheckPure.UPDATE_DIR_NAME).canonicalFile
        val f = File(dir, name).canonicalFile
        if (f.parentFile != dir || !f.isFile) throw FileNotFoundException("no such file")
        return f
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw FileNotFoundException("read-only")
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = try { fileFor(uri) } catch (_: Exception) { return null }
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = arrayOfNulls<Any>(cols.size)
        for (i in cols.indices) when (cols[i]) {
            OpenableColumns.DISPLAY_NAME -> row[i] = f.name
            OpenableColumns.SIZE -> row[i] = f.length()
        }
        return MatrixCursor(cols).apply { addRow(row) }
    }

    override fun getType(uri: Uri): String = UpdateCheckPure.APK_MIME_TYPE
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
