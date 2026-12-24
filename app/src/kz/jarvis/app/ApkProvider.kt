package kz.jarvis.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/**
 * Отдаёт скачанный APK установщику Android через `content://`.
 *
 * Начиная с Android 7 нельзя открывать `file://` в другом приложении, а тянуть
 * androidx ради FileProvider незачем — здесь ровно то, что нужно: один файл
 * из `cacheDir/updates`, только на чтение и только по гранту URI.
 */
class ApkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = resolve(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = cursor.newRow()
        for (col in cols) {
            when (col) {
                OpenableColumns.DISPLAY_NAME -> row.add(file.name)
                OpenableColumns.SIZE -> row.add(file.length())
                else -> row.add(null)
            }
        }
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val file = resolve(uri) ?: return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** Только файлы внутри кэша обновлений: никаких «../». */
    private fun resolve(uri: Uri): File? {
        val name = uri.lastPathSegment?.trim().orEmpty()
        if (name.isEmpty() || name.contains('/') || name.contains("..")) return null
        val ctx: Context = context ?: return null
        val dir = File(ctx.cacheDir, "updates")
        val file = File(dir, name)
        if (!file.exists() || !file.isFile) return null
        return try {
            if (file.canonicalPath.startsWith(dir.canonicalPath)) file else null
        } catch (e: Exception) {
            null
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
