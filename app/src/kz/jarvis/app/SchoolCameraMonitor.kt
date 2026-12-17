package kz.jarvis.app

import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Explicitly opted-in observer for newly inserted images in known camera folders.
 * It never enumerates the gallery: row notifications are queried directly; collection fallbacks
 * are limited to five recent rows and a short creation-time window.
 */
object SchoolCameraMonitor {
    data class Result(val at: Long, val model: String, val text: String, val failed: Boolean)

    private const val MAX_AGE_MS = 2 * 60_000L
    private const val MAX_PENDING_ROWS = 5
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    @Volatile private var observer: ContentObserver? = null
    @Volatile var latestResult: Result? = null
        private set
    @Volatile private var resultListener: ((Result) -> Unit)? = null

    fun setResultListener(listener: ((Result) -> Unit)?) {
        resultListener = listener
    }

    fun hasImagePermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES
        else android.Manifest.permission.READ_EXTERNAL_STORAGE
        return context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun hasResultNotificationPermission(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    @Synchronized
    fun refresh(context: Context) {
        val app = context.applicationContext
        val shouldWatch = Prefs.schoolExternalCamera(app) && Prefs.schoolEnabled(app) &&
            Prefs.schoolAutoUpload(app) && hasImagePermission(app) && hasResultNotificationPermission(app)
        if (!shouldWatch) {
            observer?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
            observer = null
            return
        }
        if (observer != null) return
        if (Prefs.schoolCameraMonitorSince(app) == 0L) {
            Prefs.setSchoolCameraMonitorSince(app, System.currentTimeMillis())
        }
        val created = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                val change = uri ?: MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                // Camera providers often emit one notification before finishing the write.
                main.postDelayed({
                    worker.execute { inspectChange(app, change) }
                }, 1500L)
            }
        }
        runCatching {
            app.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, created
            )
            observer = created
        }.onFailure { observer = null }
    }

    fun stop(context: Context) {
        Prefs.setSchoolExternalCamera(context, false)
        synchronized(this) { refresh(context) }
    }

    private fun inspectChange(context: Context, changedUri: Uri) {
        if (!stillPermitted(context)) return
        val rows = queryRecentRows(context, changedUri)
        for (row in rows) {
            if (!isEligible(context, row)) continue
            if (!Prefs.schoolEnabled(context) || !Prefs.schoolAutoUpload(context) ||
                !Prefs.schoolExternalCamera(context) || !isScheduleActive(context)
            ) continue
            val id = row.uri.toString()
            if (id in Prefs.schoolCameraSeen(context)) continue
            Prefs.markSchoolCameraSeen(context, id)
            process(context, row)
        }
    }

    private fun stillPermitted(context: Context): Boolean =
        Prefs.schoolExternalCamera(context) && Prefs.schoolEnabled(context) &&
            Prefs.schoolAutoUpload(context) && hasImagePermission(context) && hasResultNotificationPermission(context)

    private fun isScheduleActive(context: Context): Boolean = SchoolSchedule.isActive(
        java.time.Instant.now(), Prefs.schoolZone(context), Prefs.schoolStart(context), Prefs.schoolEnd(context)
    )

    private data class PhotoRow(val uri: Uri, val createdAt: Long, val mime: String, val path: String)

    private fun queryRecentRows(context: Context, changedUri: Uri): List<PhotoRow> {
        val projection = buildList {
            add(MediaStore.Images.Media._ID)
            add(MediaStore.Images.Media.DATE_ADDED)
            add(MediaStore.Images.Media.MIME_TYPE)
            if (Build.VERSION.SDK_INT >= 29) add(MediaStore.Images.Media.RELATIVE_PATH)
            else add(MediaStore.Images.Media.DATA)
        }.toTypedArray()
        val isItem = changedUri.lastPathSegment?.toLongOrNull() != null &&
            changedUri.toString() != MediaStore.Images.Media.EXTERNAL_CONTENT_URI.toString()
        val target = if (isItem) changedUri else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val sinceSeconds = (Prefs.schoolCameraMonitorSince(context) / 1000L).coerceAtLeast(0L)
        val selection = if (isItem) null else "${MediaStore.Images.Media.DATE_ADDED} >= ?"
        val args = if (isItem) null else arrayOf(sinceSeconds.toString())
        val sort = if (isItem) null else "${MediaStore.Images.Media.DATE_ADDED} DESC LIMIT $MAX_PENDING_ROWS"
        return try {
            context.contentResolver.query(target, projection, selection, args, sort)?.use { cursor ->
                readRows(cursor)
            }.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun readRows(cursor: Cursor): List<PhotoRow> {
        val idCol = cursor.getColumnIndex(MediaStore.Images.Media._ID)
        val dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
        val mimeCol = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
        val pathColumn = if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.RELATIVE_PATH else MediaStore.Images.Media.DATA
        val pathCol = cursor.getColumnIndex(pathColumn)
        if (idCol < 0 || dateCol < 0 || mimeCol < 0 || pathCol < 0) return emptyList()
        val result = ArrayList<PhotoRow>()
        while (cursor.moveToNext()) {
            val rowId = cursor.getLong(idCol)
            val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, rowId.toString())
            result += PhotoRow(uri, cursor.getLong(dateCol) * 1000L, cursor.getString(mimeCol).orEmpty(), cursor.getString(pathCol).orEmpty())
        }
        return result
    }

    private fun isEligible(context: Context, row: PhotoRow): Boolean {
        val now = System.currentTimeMillis()
        return row.createdAt >= Prefs.schoolCameraMonitorSince(context) &&
            now - row.createdAt in 0..MAX_AGE_MS &&
            row.mime.startsWith("image/", ignoreCase = true) &&
            ExternalPhotoPolicy.isCameraDirectory(row.path)
    }

    private fun process(context: Context, row: PhotoRow) {
        if (!busy.compareAndSet(false, true)) return
        worker.execute {
            val app = context.applicationContext
            val provider = Providers.byId("gemini")
            var asyncStarted = false
            try {
                if (!stillPermitted(app) || !isScheduleActive(app)) return@execute
                val bytes = SchoolImageCompressor.fromUri(app, row.uri)
                if (!stillPermitted(app) || !isScheduleActive(app)) return@execute
                val key = Prefs.apiKey(app, provider)
                val model = Prefs.model(app, provider)
                if (key.isBlank()) {
                    publish(app, model, "UPLOAD FAILED: Gemini API key отсутствует.", true)
                    return@execute
                }
                GeminiClient.analyzeImageAsync(
                    key, model, Prefs.baseUrl(app, provider), bytes,
                    SchoolModeActivity.schoolInstruction()
                ) { response ->
                    publish(app, model, response, response.startsWith("UPLOAD FAILED:"))
                    busy.set(false)
                }
                asyncStarted = true
            } catch (e: Exception) {
                publish(app, Prefs.model(app, provider), "UPLOAD FAILED: ${e.message ?: "не удалось прочитать фото"}", true)
            } finally {
                if (!asyncStarted) busy.set(false)
            }
        }
    }

    private fun publish(context: Context, model: String, answer: String, failed: Boolean) {
        val result = Result(System.currentTimeMillis(), model, answer, failed)
        latestResult = result
        main.post { resultListener?.invoke(result) }
        SchoolHistoryStore.add(context, model, answer, failed)
        Notify.schoolResult(context, model, answer, failed)
    }
}
