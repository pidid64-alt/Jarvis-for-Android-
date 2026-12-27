package kz.jarvis.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Панель результата «JARVIS SCREEN ANALYSIS»: контекст, готовый ответ,
 * повторная озвучка, копирование и подробный разбор. Панель остаётся на
 * экране после озвучки — ответ можно перечитать.
 */
class ScreenAnalysisActivity : Activity() {

    private lateinit var page: LinearLayout
    private lateinit var tvState: TextView
    private lateinit var tvAnswer: TextView
    private lateinit var tvContext: TextView
    private var tts: TtsController? = null
    private var mode = VisionPrompt.Mode.SHORT
    private var source = VisionPrompt.Source.SCREEN
    private var question = ""
    private var answer = ""
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_page)
        source = try {
            VisionPrompt.Source.valueOf(
                intent.getStringExtra(ScreenIntel.EXTRA_SOURCE)
                    ?: VisionPrompt.Source.SCREEN.name
            )
        } catch (e: Exception) {
            VisionPrompt.Source.SCREEN
        }
        tvState = findViewById(R.id.tvState)
        page = findViewById(R.id.page)
        findViewById<android.widget.ImageView>(R.id.btnBack).setOnClickListener { finish() }

        mode = try {
            VisionPrompt.Mode.valueOf(
                intent.getStringExtra(ScreenIntel.EXTRA_MODE) ?: Prefs.screenLastMode(this)
            )
        } catch (e: Exception) {
            VisionPrompt.Mode.SHORT
        }
        findViewById<TextView>(R.id.tvTitle).text = VisionPrompt.header(mode, source)
        question = intent.getStringExtra(ScreenIntel.EXTRA_QUESTION).orEmpty()
        answer = intent.getStringExtra(ScreenIntel.EXTRA_ANSWER).orEmpty()
        if (answer.isBlank()) answer = "Ответа пока нет, сэр."

        tts = TtsController(this, { }).apply { enabled = Prefs.ttsOn(this@ScreenAnalysisActivity) }
        build()
        speak()
    }

    override fun onPause() {
        tts?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun build() {
        page.removeAllViews()
        tvState.text = when (mode) {
            VisionPrompt.Mode.SHORT -> "краткий ответ"
            VisionPrompt.Mode.DETAILED -> "подробно"
            VisionPrompt.Mode.REPLY -> "вариант ответа"
            VisionPrompt.Mode.FULL -> "полный разбор"
        }

        val head = Ui.card(this)
        head.addView(Ui.title(this, VisionPrompt.header(mode, source)))
        tvContext = Ui.dim(
            this,
            if (question.isBlank()) "Контекст: снимок экрана по вашей команде"
            else "Вы сказали: «${question.take(160)}»"
        )
        head.addView(tvContext)
        page.addView(head)

        val bodyCard = Ui.card(this)
        bodyCard.addView(Ui.title(this, "Ответ"))
        tvAnswer = Ui.body(this, answer)
        tvAnswer.setTextIsSelectable(true)
        bodyCard.addView(tvAnswer)
        page.addView(bodyCard)

        val actions = Ui.buttonRow(this)
        val speakBtn = Ui.button(this, "Озвучить", filled = true)
        val copyBtn = Ui.button(this, "Копировать")
        val moreBtn = Ui.button(this, "Подробнее")
        speakBtn.setOnClickListener { speak() }
        copyBtn.setOnClickListener {
            val clip = getSystemService(ClipboardManager::class.java)
            clip.setPrimaryClip(ClipData.newPlainText("JARVIS", answer))
            Ui.toast(this, "Ответ скопирован")
        }
        moreBtn.setOnClickListener { deeper() }
        actions.addView(speakBtn)
        actions.addView(copyBtn)
        actions.addView(moreBtn)
        page.addView(actions)
        page.addView(Ui.space(this, 8))

        val settingsCard = Ui.card(this)
        settingsCard.addView(Ui.title(this, "Параметры анализа"))
        settingsCard.addView(Ui.body(this, Vision.providerHint(this)))
        settingsCard.addView(Ui.dim(this, "Отправка снимков в ИИ: " +
            if (Prefs.screenSendImage(this)) "включена" else "выключена"))
        val row = Ui.buttonRow(this)
        val toggle = Ui.button(
            this,
            if (Prefs.screenSendImage(this)) "Не отправлять снимки" else "Разрешить снимки"
        )
        toggle.setOnClickListener {
            Prefs.setScreenSendImage(this, !Prefs.screenSendImage(this))
            build()
        }
        val settings = Ui.button(this, "Настройки")
        settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        row.addView(toggle)
        row.addView(settings)
        settingsCard.addView(row)
        page.addView(settingsCard)

        page.addView(Ui.hint(this, "Скажите «Джарвис, скажи ответ», «объясни полностью», " +
            "«что мне ответить» или «проанализируй экран полностью»."))
    }

    private fun speak() {
        if (Prefs.ttsOn(this)) {
            tts?.speak(VisionPrompt.speakable(answer, mode))
        }
    }

    private fun deeper() {
        if (busy) return
        busy = true
        tvState.text = "анализирую…"
        Thread {
            ScreenIntel.deeper(this, question) { text ->
                runOnUiThread {
                    busy = false
                    answer = text
                    mode = VisionPrompt.Mode.DETAILED
                    build()
                    speak()
                }
            }
        }.start()
    }
}
