package kz.jarvis.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import java.util.concurrent.atomic.AtomicBoolean

/**
 * «Джарвис, посмотри вокруг» — один кадр с камеры и ответ голосом.
 *
 * Почему отдельное окно, а не служба: Android запрещает доступ к камере из
 * фона, и обходить это не нужно. Окно прозрачное, без интерфейса, показывается
 * поверх текущего приложения (у Джарвиса уже есть разрешение «поверх других
 * окон» — иначе не работала бы и сфера), делает один кадр и закрывается.
 *
 * Ничего не записывается: кадр уходит в мультимодальную модель и забывается.
 */
class CameraActivity : Activity() {

    companion object {
        const val EXTRA_QUESTION = "camera_question"
        const val EXTRA_MODE = "camera_mode"
        private const val REQ_CAMERA = 21

        /** Окно для службы и движка команд: вопрос и режим разбора. */
        fun intent(c: Context, question: String, mode: VisionPrompt.Mode): Intent =
            Intent(c, CameraActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_QUESTION, question)
                .putExtra(EXTRA_MODE, mode.name)
    }

    private var question = ""
    private var mode = VisionPrompt.Mode.FULL
    /** Ответ должен прозвучать ровно один раз, даже при гонке колбэков. */
    private val answered = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        question = intent.getStringExtra(EXTRA_QUESTION).orEmpty()
        mode = try {
            VisionPrompt.Mode.valueOf(
                intent.getStringExtra(EXTRA_MODE) ?: VisionPrompt.Mode.FULL.name
            )
        } catch (e: Exception) {
            VisionPrompt.Mode.FULL
        }
        window.setBackgroundDrawableResource(android.R.color.transparent)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        shoot()
    }

    override fun onRequestPermissionsResult(
        code: Int,
        permissions: Array<out String>,
        results: IntArray
    ) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != REQ_CAMERA) return
        val granted = results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED
        if (granted) {
            shoot()
        } else {
            answer("Без разрешения на камеру я не смогу посмотреть, сэр.")
        }
    }

    private fun shoot() {
        CameraShot.capture(this) { jpeg, error ->
            if (jpeg == null) {
                answer(error ?: "Кадр не получился, сэр.")
                return@capture
            }
            Thread {
                val raw = Vision.analyze(
                    this, mode, jpeg, question, VisionPrompt.Source.CAMERA
                )
                val full = VisionPrompt.cleanAnswer(raw)
                // Панель показывает полный ответ, голос — первые абзацы:
                // иначе описание комнаты читается вслух минуту.
                ScreenIntel.openPanel(this, mode, question, full, VisionPrompt.Source.CAMERA)
                answer(VisionPrompt.speakable(full, mode))
            }.start()
        }
    }

    /** Сказать вслух и закрыться. */
    private fun answer(text: String) {
        if (!answered.compareAndSet(false, true)) return
        try {
            Speaker.once(applicationContext, text) {
                try { finish() } catch (e: Exception) { }
            }
        } catch (e: Exception) {
            try { finish() } catch (e2: Exception) { }
        }
    }
}
