package kz.jarvis.app

import android.app.Activity
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.util.ArrayDeque

/**
 * Снимок экрана через MediaProjection — только после системного разрешения,
 * которое пользователь выдаёт в диалоге Android. Служба живёт, пока активно
 * разрешение: каждый снимок делается по команде, ничего не записывается
 * постоянно и не отправляется без команды.
 *
 * Защищённые окна (банки, пароли) система не отдаёт — это её ограничение,
 * обходить его нельзя и не нужно.
 */
class ScreenCaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "screen_result_code"
        const val EXTRA_RESULT_DATA = "screen_result_data"
        private const val NOTIF_ID = 81

        @Volatile
        var instance: ScreenCaptureService? = null
            private set

        fun start(c: Context, resultCode: Int, data: Intent) {
            val i = Intent(c, ScreenCaptureService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            try {
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i)
                else c.startService(i)
            } catch (e: Exception) {
                ScreenIntel.lastError = "Не удалось запустить службу снимка экрана: ${e.message?.take(80)}"
            }
        }

        fun stop(c: Context) {
            try {
                c.stopService(Intent(c, ScreenCaptureService::class.java))
            } catch (e: Exception) { }
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var width = 0
    private var height = 0
    private var density = 1
    /** Запрос кадра: свои размер и качество у каждого (снимок 1280, созвон 540). */
    private class Shot(
        val cb: (ByteArray?) -> Unit,
        val maxSide: Int,
        val quality: Int
    ) {
        @Volatile var done = false
    }

    private val awaiting = ArrayDeque<Shot>()
    /** Последний кадр для каждого запрошенного размера: на неподвижном экране новых нет. */
    private val lastBySide = HashMap<Int, ByteArray?>()
    private var lastFrame: ByteArray? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // пользователь или система отозвали разрешение
            releaseProjection()
            ScreenIntel.lastError = "Разрешение на снимок экрана отозвано."
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        promote()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote()
        if (projection != null) return START_NOT_STICKY
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (code != Activity.RESULT_OK || data == null) {
            ScreenIntel.lastError = "Разрешение на снимок экрана не выдано."
            stopSelf()
            return START_NOT_STICKY
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = try {
            mpm.getMediaProjection(code, data)
        } catch (e: Exception) {
            null
        }
        val p = projection
        if (p == null) {
            ScreenIntel.lastError = "Система не выдала доступ к экрану."
            stopSelf()
            return START_NOT_STICKY
        }
        // На Android 14+ обработчик нужно зарегистрировать до создания дисплея
        p.registerCallback(projectionCallback, ui)

        val dm = resources.displayMetrics
        width = dm.widthPixels
        height = dm.heightPixels
        density = dm.densityDpi
        try {
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).apply {
                setOnImageAvailableListener({ r -> onFrame(r) }, ui)
            }
            display = p.createVirtualDisplay(
                "jarvis-screen",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface, null, ui
            )
            ScreenIntel.lastError = null
        } catch (e: Exception) {
            ScreenIntel.lastError = "Не удалось создать виртуальный экран: ${e.message?.take(80)}"
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Просит один кадр. Ответ — JPEG-байты или null. */
    fun capture(cb: (ByteArray?) -> Unit) = capture(cb, 2500)

    /**
     * То же, но с явным сроком ожидания нового кадра.
     *
     * Созвону некогда ждать: если экран не меняется, отдаём последний кадр
     * через 400 мс, иначе картинка «замерзала» бы на 2,5 секунды.
     */
    fun capture(cb: (ByteArray?) -> Unit, timeoutMs: Long) =
        capture(cb, timeoutMs, 1280, 65)

    /**
     * Кадр под конкретную задачу: [maxSide] — длинная сторона, [quality] — JPEG.
     *
     * Размер и качество важны: снимок для разбора идёт в 1280 точек, а кадр
     * созвона обязан уложиться в предел сети (540 точек, 45 %) — иначе каждый
     * кадр отбрасывался как слишком большой и второй телефон не видел ничего.
     */
    fun capture(cb: (ByteArray?) -> Unit, timeoutMs: Long, maxSide: Int, quality: Int) {
        ui.post {
            if (reader == null) {
                cb(bestLast(maxSide))
                return@post
            }
            val shot = Shot(cb, NetStream.shotSide(maxSide), NetStream.shotQuality(quality))
            synchronized(awaiting) { awaiting.addLast(shot) }
            // совсем нечего отдать — просим систему перерисовать: на неподвижном
            // экране MediaProjection сам кадров не присылает, и созвон начинался
            // с пустоты
            if (bestLast(shot.maxSide) == null) nudge()
            ui.postDelayed({ give(shot) }, timeoutMs)
        }
    }

    /** Отдать ожидающему запросу последний известный кадр (или null). */
    private fun give(shot: Shot) {
        if (shot.done) return
        shot.done = true
        synchronized(awaiting) { awaiting.remove(shot) }
        shot.cb(bestLast(shot.maxSide))
    }

    /** Последний кадр нужного размера, иначе любой — лучше, чем ничего. */
    private fun bestLast(maxSide: Int): ByteArray? =
        synchronized(lastBySide) {
            lastBySide[maxSide] ?: lastBySide.entries
                .filter { it.value != null }
                .minByOrNull { kotlin.math.abs(it.key - maxSide) }?.value
                ?: lastFrame
        }

    /**
     * На неподвижном экране MediaProjection новых кадров не даёт. Просим
     * перерисовать: resize тем же размером заставляет систему отдать кадр.
     */
    private fun nudge() {
        try {
            val d = display ?: return
            if (width <= 0 || height <= 0) return
            d.resize(width, height, density)
        } catch (e: Exception) { }
    }

    private fun onFrame(r: ImageReader) {
        val image: Image = try {
            r.acquireLatestImage()
        } catch (e: Exception) {
            return
        }
        var source: Bitmap? = null
        try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width
            val bitmap = Bitmap.createBitmap(
                width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(plane.buffer)
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)
            if (bitmap != cropped) bitmap.recycle()
            source = cropped
        } catch (e: Exception) {
            ScreenIntel.lastError = "Не смог прочитать кадр экрана: ${e.message?.take(80)}"
        } finally {
            try { image.close() } catch (e: Exception) { }
        }
        val shot = source
        if (shot == null) return
        val jobs = synchronized(awaiting) {
            val list = awaiting.toList()
            awaiting.clear()
            list
        }
        // кадр смотрят только по запросу: без запросов не жжём процессор
        if (jobs.isEmpty()) {
            if (!shot.isRecycled) shot.recycle()
            return
        }
        try {
            // один и тот же кадр — в нужном размере и качестве для каждого запроса
            val sizes = jobs.map { it.maxSide }.distinct()
            val encoded = HashMap<Int, ByteArray?>()
            for (side in sizes) {
                val quality = jobs.firstOrNull { it.maxSide == side }?.quality ?: 65
                encoded[side] = encode(shot, side, quality)
            }
            synchronized(lastBySide) {
                for ((side, bytes) in encoded) {
                    if (bytes != null) lastBySide[side] = bytes
                }
            }
            lastFrame = encoded.values.firstOrNull { it != null }
            for (j in jobs) j.done = true
            for (j in jobs) j.cb(encoded[j.maxSide])
        } finally {
            if (!shot.isRecycled) shot.recycle()
        }
    }

    /** Сжать кадр под заданный размер и качество. */
    private fun encode(source: Bitmap, maxSide: Int, quality: Int): ByteArray? = try {
        val target = VisionPrompt.scaledSize(width, height, maxSide)
        val scaled = if (target.first == source.width && target.second == source.height) source
        else Bitmap.createScaledBitmap(source, target.first, target.second, true)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== source) scaled.recycle()
        out.toByteArray()
    } catch (e: Exception) {
        ScreenIntel.lastError = "Не смог сжать кадр экрана: ${e.message?.take(80)}"
        null
    }

    private fun promote() {
        try {
            val n: Notification = Notify.screenService(this)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            ScreenIntel.lastError = "Служба снимка экрана не смогла выйти на передний план: ${e.message?.take(80)}"
        }
    }

    private fun releaseProjection() {
        try { display?.release() } catch (e: Exception) { }
        display = null
        try { reader?.close() } catch (e: Exception) { }
        reader = null
        try { projection?.stop() } catch (e: Exception) { }
        projection = null
        val shots = synchronized(awaiting) {
            val list = awaiting.toList(); awaiting.clear(); list
        }
        for (sh in shots) {
            sh.done = true
            sh.cb(bestLast(sh.maxSide))
        }
    }

    override fun onDestroy() {
        instance = null
        releaseProjection()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Exception) { }
        super.onDestroy()
    }
}
