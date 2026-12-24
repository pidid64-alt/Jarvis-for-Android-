package kz.jarvis.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager

/**
 * Связка «голосовая команда → снимок экрана → мультимодальная модель → панель
 * результата». Разрешение на снимок спрашивается системным диалогом Android
 * (MediaProjection) каждый раз, когда оно нужно, — скрытого захвата нет.
 */
object ScreenIntel {

    const val EXTRA_MODE = "screen_mode"
    const val EXTRA_QUESTION = "screen_question"
    const val EXTRA_ANSWER = "screen_answer"

    /** Последняя ошибка — показывается на панели и озвучивается. */
    @Volatile
    var lastError: String? = null

    fun isActive(): Boolean = ScreenCaptureService.instance != null

    /** Команда про экран: собирает ответ или просит разрешение. */
    fun outcome(c: Context, mode: VisionPrompt.Mode, userSaid: String): CommandEngine.Outcome {
        if (!Prefs.screenSendImage(c)) {
            return CommandEngine.Outcome(
                "Отправка снимков экрана в ИИ выключена, сэр. Включите её в настройках — " +
                    "иначе я не смогу прочитать экран."
            )
        }
        if (!Llm.ready(c)) {
            return CommandEngine.Outcome(Llm.missingKeyText(c), openApp = true)
        }
        if (isActive()) {
            return CommandEngine.Outcome(
                "Смотрю экран, сэр.",
                async = { ctx, cb ->
                    analyzeCurrent(ctx, mode, userSaid) { answer -> cb(answer) }
                }
            )
        }
        // разрешения ещё нет — открываем окно, оно покажет системный диалог
        val i = Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_MODE, mode.name)
            .putExtra(EXTRA_QUESTION, userSaid)
        return CommandEngine.Outcome(
            "Нужно разрешение на снимок экрана, сэр. Подтвердите системный запрос.",
            launch = i
        )
    }

    /** Системный диалог разрешения (только из Activity). */
    fun requestConsent(a: Activity, mode: VisionPrompt.Mode, question: String, requestCode: Int) {
        val mpm = a.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val i = mpm.createScreenCaptureIntent()
        a.startActivityForResult(i, requestCode)
        Prefs.setScreenLastMode(a, mode.name)
        pendingQuestion = question
    }

    /** Вопрос пользователя, который ждёт снимка. */
    @Volatile
    var pendingQuestion: String = ""

    /** После согласия: служба уже запущена, снимаем кадр и анализируем. */
    fun analyzeCurrent(c: Context, mode: VisionPrompt.Mode, userSaid: String, cb: (String) -> Unit) {
        val service = ScreenCaptureService.instance
        if (service == null) {
            val msg = lastError ?: "Разрешение на снимок экрана не выдано, сэр."
            cb(msg)
            return
        }
        service.capture { jpeg ->
            if (jpeg == null || jpeg.isEmpty()) {
                val msg = lastError ?: "Не удалось получить снимок экрана, сэр."
                cb(msg)
                return@capture
            }
            Thread {
                val raw = Vision.analyze(c, mode, jpeg, userSaid)
                val answer = VisionPrompt.cleanAnswer(raw)
                if (!answer.startsWith("Ошибка") && !answer.contains("проверьте API-ключ")) {
                    openPanel(c, mode, userSaid, answer)
                }
                cb(answer)
            }.start()
        }
    }

    /** Панель результата: остаётся на экране и после озвучки. */
    fun openPanel(c: Context, mode: VisionPrompt.Mode, question: String, answer: String) {
        val i = Intent(c, ScreenAnalysisActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_MODE, mode.name)
            .putExtra(EXTRA_QUESTION, question)
            .putExtra(EXTRA_ANSWER, answer)
        try {
            c.startActivity(i)
        } catch (e: Exception) {
            lastError = "Не смог открыть панель результата: ${e.message?.take(80)}"
        }
    }

    /** «Объясни подробнее» из панели: новый снимок или последний кадр. */
    fun deeper(c: Context, question: String, cb: (String) -> Unit) {
        val service = ScreenCaptureService.instance
        if (service == null) {
            cb("Разрешение на снимок экрана уже истекло, сэр. Скажите «Джарвис, скажи ответ» — и я спрошу его снова.")
            return
        }
        service.capture { jpeg ->
            if (jpeg == null) {
                cb(lastError ?: "Снимок не получился, сэр.")
                return@capture
            }
            Thread {
                cb(VisionPrompt.cleanAnswer(Vision.analyze(c, VisionPrompt.Mode.DETAILED, jpeg, question)))
            }.start()
        }
    }

    fun help(): String = """
        Анализ экрана:
        • «скажи ответ» — краткий ответ по тому, что на экране
        • «объясни полностью» — подробный разбор
        • «что мне ответить» — готовый текст ответа в переписке
        • «проанализируй экран полностью» — что открыто и что можно сделать
        Разрешение на снимок спрашивает сама система Android; отправку снимков
        в ИИ можно выключить в настройках.
    """.trimIndent()
}
