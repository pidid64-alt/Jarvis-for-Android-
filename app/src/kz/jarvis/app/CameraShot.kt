package kz.jarvis.app

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Один кадр с камеры по голосовой команде.
 *
 * Никакой записи и фоновой съёмки: камера открывается на долю секунды, делает
 * ОДИН снимок и закрывается. Вызывать только из видимого окна
 * ([CameraActivity]) — Android запрещает доступ к камере из фона, и это
 * правильно.
 *
 * Файл зависит от Android, поэтому в scripts/test-logic.sh не входит; правила
 * «что считать командой про камеру» живут в [VisionPrompt] и покрыты тестами.
 */
object CameraShot {

    private const val OPEN_TIMEOUT_MS = 3_500L
    private const val CAPTURE_TIMEOUT_MS = 5_000L
    /** Длинная сторона кадра: больше не нужно, а трафик и токены растут. */
    private const val MAX_SIDE = 1280

    /** Есть ли вообще камера на устройстве. */
    fun available(c: Context): Boolean =
        c.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    /**
     * Делает кадр и отдаёт JPEG. Колбэк вызывается ровно один раз —
     * либо снимок, либо человеческое объяснение, почему не вышло.
     *
     * Колбэк всегда приходит в ГЛАВНОМ потоке. Камера отдаёт кадр в своём
     * фоновом потоке, и раньше окно оплаты обновляло из него надписи —
     * Android убивал процесс («Only the original thread that created a view
     * hierarchy can touch its views»), и приложение перезапускалось как раз
     * через пару секунд после открытия экрана.
     */
    fun capture(c: Context, onDone: (jpeg: ByteArray?, error: String?) -> Unit) {
        val done = AtomicBoolean(false)
        val app = c.applicationContext
        val main = Handler(Looper.getMainLooper())
        val finished: (ByteArray?, String?) -> Unit = { jpeg, err ->
            if (done.compareAndSet(false, true)) {
                if (Looper.myLooper() == Looper.getMainLooper()) onDone(jpeg, err)
                else main.post { onDone(jpeg, err) }
            }
        }
        if (!available(app)) {
            finished(null, "На этом телефоне нет камеры, сэр.")
            return
        }
        if (app.checkSelfPermission(android.Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            finished(null, "Нет разрешения на камеру, сэр.")
            return
        }

        val thread = HandlerThread("jarvis-camera").apply { start() }
        val handler = Handler(thread.looper)
        val manager = app.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            thread.quitSafely()
            finished(null, "Камера недоступна, сэр.")
            return
        }

        // Таймаут на весь сценарий: камера может быть занята другим приложением
        handler.postDelayed({
            finished(null, "Камера не ответила: возможно, её занимает другое приложение.")
            thread.quitSafely()
        }, OPEN_TIMEOUT_MS + CAPTURE_TIMEOUT_MS)

        val cameraId = pickCamera(manager)
        if (cameraId == null) {
            thread.quitSafely()
            finished(null, "Не нашёл камеру, сэр.")
            return
        }

        // Собираем всё, что нужно закрыть после снимка
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var reader: ImageReader? = null

        fun closeAll() {
            try { session?.close() } catch (e: Exception) { }
            try { device?.close() } catch (e: Exception) { }
            try { reader?.close() } catch (e: Exception) { }
            session = null
            device = null
            reader = null
        }

        try {
            val map = manager.getCameraCharacteristics(cameraId)
            val size = map.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val (w, h) = VisionPrompt.scaledSize(size?.width ?: 1280, size?.height ?: 720, MAX_SIDE)
            val imageReader = ImageReader.newInstance(w, h, ImageFormat.JPEG, 2)
            reader = imageReader
            imageReader.setOnImageAvailableListener({ r ->
                val bytes = try {
                    r.acquireLatestImage()?.use { img ->
                        val buf = img.planes[0].buffer
                        ByteArray(buf.remaining()).also { buf.get(it) }
                    }
                } catch (e: Exception) {
                    null
                }
                closeAll()
                thread.quitSafely()
                val shrunk = bytes?.let { shrink(it, VisionPrompt.MAX_IMAGE_BYTES) }
                if (shrunk == null || shrunk.isEmpty()) {
                    finished(null, "Кадр не получился, сэр.")
                } else {
                    finished(shrunk, null)
                }
            }, handler)

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    device = camera
                    try {
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(imageReader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    session = s
                                    try {
                                        val req = camera.createCaptureRequest(
                                            CameraDevice.TEMPLATE_STILL_CAPTURE
                                        ).apply {
                                            addTarget(imageReader.surface)
                                            set(
                                                CaptureRequest.CONTROL_AF_MODE,
                                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                            )
                                            set(CaptureRequest.CONTROL_AE_MODE,
                                                CaptureRequest.CONTROL_AE_MODE_ON)
                                        }.build()
                                        s.capture(req, null, handler)
                                    } catch (e: Exception) {
                                        closeAll()
                                        thread.quitSafely()
                                        finished(null, "Не смог снять кадр: ${e.message?.take(60)}")
                                    }
                                }

                                override fun onConfigureFailed(s: CameraCaptureSession) {
                                    closeAll()
                                    thread.quitSafely()
                                    finished(null, "Камера не смогла подготовиться, сэр.")
                                }
                            },
                            handler
                        )
                    } catch (e: Exception) {
                        closeAll()
                        thread.quitSafely()
                        finished(null, "Ошибка камеры: ${e.message?.take(60)}")
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    closeAll()
                    thread.quitSafely()
                    finished(null, "Камеру забрало другое приложение, сэр.")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    closeAll()
                    thread.quitSafely()
                    finished(null, "Камера вернула ошибку $error, сэр.")
                }
            }, handler)
        } catch (e: SecurityException) {
            thread.quitSafely()
            finished(null, "Нет доступа к камере, сэр.")
        } catch (e: Exception) {
            closeAll()
            thread.quitSafely()
            finished(null, "Камера недоступна: ${e.message?.take(60)}")
        }
    }

    /** Задняя камера, если её нет — любая другая. */
    private fun pickCamera(manager: CameraManager): String? = try {
        val ids = manager.cameraIdList
        ids.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: ids.firstOrNull()
    } catch (e: Exception) {
        null
    }

    /**
     * Ужимает кадр до разумного размера: телефон отдаёт 3–5 МБ, а модели
     * хватает 1280 точек по длинной стороне и качества 70.
     */
    fun shrink(jpeg: ByteArray, maxBytes: Int): ByteArray? {
        if (jpeg.size <= maxBytes) return jpeg
        return try {
            var sample = 1
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            while (bounds.outWidth / sample > MAX_SIDE) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null
            var quality = 70
            var out: ByteArrayOutputStream
            var bytes: ByteArray
            while (true) {
                out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
                bytes = out.toByteArray()
                if (bytes.size <= maxBytes || quality <= 35) break
                quality -= 15
            }
            bmp.recycle()
            bytes
        } catch (e: Exception) {
            null
        }
    }
}
