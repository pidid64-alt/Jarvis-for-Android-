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
    private val awaiting = ArrayDeque<(ByteArray?) -> Unit>()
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
    fun capture(cb: (ByteArray?) -> Unit, timeoutMs: Long) {
        ui.post {
            if (reader == null) {
                cb(lastFrame)
                return@post
            }
            synchronized(awaiting) { awaiting.addLast(cb) }
            // кадр придёт сам при изменении экрана; подтолкнём перерисовкой
            if (awaiting.size == 1) {
                ui.postDelayed({
                    val still = synchronized(awaiting) { awaiting.isEmpty() }
                    if (!still) {
                        // кадр не пришёл за 2.5 с — отдаём последний известный
                        val callbacks = synchronized(awaiting) {
                            val list = awaiting.toList(); awaiting.clear(); list
                        }
                        for (f in callbacks) f(lastFrame)
                    }
                }, timeoutMs)
            }
        }
    }

    private fun onFrame(r: ImageReader) {
        val image: Image = try {
            r.acquireLatestImage()
        } catch (e: Exception) {
            return
        }
        var jpeg: ByteArray? = null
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
            val target = VisionPrompt.scaledSize(width, height, 1280)
            val scaled = if (target.first == width && target.second == height) cropped
            else Bitmap.createScaledBitmap(cropped, target.first, target.second, true)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 65, out)
            jpeg = out.toByteArray()
            if (bitmap != cropped) bitmap.recycle()
            if (cropped != scaled) cropped.recycle()
            if (scaled != cropped) scaled.recycle()
        } catch (e: Exception) {
            ScreenIntel.lastError = "Не смог прочитать кадр экрана: ${e.message?.take(80)}"
        } finally {
            try { image.close() } catch (e: Exception) { }
        }
        lastFrame = jpeg
        val callbacks = synchronized(awaiting) {
            val list = awaiting.toList()
            awaiting.clear()
            list
        }
        for (cb in callbacks) cb(jpeg)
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
        val callbacks = synchronized(awaiting) {
            val list = awaiting.toList(); awaiting.clear(); list
        }
        for (cb in callbacks) cb(lastFrame)
    }

    override fun onDestroy() {
        instance = null
        releaseProjection()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Exception) { }
        super.onDestroy()
    }
}
