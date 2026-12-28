package kz.jarvis.app

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Экран «МЕНЮ»: все разделы Джарвиса списком по порядку.
 *
 * Зачем отдельный экран вместо строки из четырёх кнопок над перепиской:
 * кнопки не объясняли, что делают («ЭКРАН» запускал анализ сразу, а «ПЛАНЫ»
 * открывал доклад), и в них не поместилось остальное — звонки, сеть, оплата
 * проезда, камера, обновления. Здесь каждый пункт подписан одной честной
 * строкой, разложен по группам и ничего не запускает неожиданно.
 *
 * Голосом работает всё то же самое — меню это не замена, а оглавление.
 */
class MenuActivity : Activity() {

    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_page)
        findViewById<TextView>(R.id.tvTitle).text = "МЕНЮ"
        findViewById<TextView>(R.id.tvState).text = "разделы"
        findViewById<ImageView>(R.id.btnBack).setOnClickListener { finish() }
        page = findViewById(R.id.page)
        build()
    }

    private fun build() {
        page.removeAllViews()
        page.addView(Ui.dim(this, "Разделы по порядку. Любой из них открывается и голосом — " +
            "меню это оглавление, а не единственный вход.").apply {
            setPadding(0, 0, 0, Ui.dp(this@MenuActivity, 4))
        })

        // ---------------------------------------------------------------- планы
        section("ПЛАНЫ И ВРЕМЯ")
        row(
            "Доклад и планы",
            "что сегодня и завтра: календарь, напоминания, заметки, погода"
        ) { startActivity(Intent(this, BriefingActivity::class.java)) }
        row(
            "Календарь и напоминания",
            "встречи, напоминания и будильники — голосом: «напомни через 20 минут»"
        ) { ask("что у меня по календарю") }

        // --------------------------------------------------------------- связь
        section("СВЯЗЬ")
        row(
            "Звонки",
            "журнал, пропущенные, выбор SIM, перезвонить одним касанием"
        ) { startActivity(Intent(this, CallsActivity::class.java)) }
        row(
            "Сеть Джарвисов",
            "второй телефон рядом: приглашение, пары, команды на другое устройство"
        ) { startActivity(Intent(this, NetworkActivity::class.java)) }

        // ------------------------------------------------------------ действия
        section("ДЕЙСТВИЯ")
        row(
            "Что на экране",
            "прочитать экран и подсказать, что ответить — нужен доступ к снимкам экрана"
        ) { screen() }
        row(
            "Посмотреть вокруг",
            "один кадр камерой и ответ голосом, ничего не записывается"
        ) {
            startActivity(CameraActivity.intent(this, "", VisionPrompt.Mode.FULL))
        }
        row(
            "Оплата проезда",
            "валидатор камерой, номер в Avtobys; платёж подтверждаете вы, не Джарвис"
        ) { startActivity(FareActivity.intent(this, "оплати проезд")) }

        // -------------------------------------------------------------- джарвис
        section("ДЖАРВИС")
        row(
            "Что я умею",
            "полный список команд по темам — в переписке"
        ) { ask("что ты умеешь") }
        row(
            "Проверить обновления",
            "новая версия и установка прямо из приложения"
        ) { ask("проверь обновления") }
        row(
            "Настройки",
            "разрешения, голос, провайдер ИИ, сеть, спец. возможности"
        ) { startActivity(Intent(this, SettingsActivity::class.java)) }

        page.addView(Ui.space(this, 6))
        page.addView(Ui.dim(this, "Анализ экрана отправляет снимок выбранному провайдеру ИИ — " +
            "выключается в настройках, пункт «Отправка снимков экрана»."))
    }

    /** Заголовок группы: мелкий, разрядкой, чтобы список читался по пунктам. */
    private fun section(text: String) {
        page.addView(TextView(this).apply {
            this.text = text
            setTextColor(getColor(R.color.cyan))
            textSize = 11.5f
            letterSpacing = 0.16f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(Ui.dp(this@MenuActivity, 2), Ui.dp(this@MenuActivity, 12),
                0, Ui.dp(this@MenuActivity, 8))
        })
    }

    /** Пункт меню: название + одна строка пояснения + стрелка. */
    private fun row(head: String, sub: String, onClick: () -> Unit) {
        page.addView(Ui.row(this, head, sub, onClick))
    }

    /** Пункт, который просто произносит команду в переписке — без новых экранов. */
    private fun ask(text: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_ASK, text)
        )
        finish()
    }

    /** Анализ экрана живёт в главном окне: там снимок и ответ рядом с перепиской. */
    private fun screen() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(ScreenIntel.EXTRA_MODE, VisionPrompt.Mode.SHORT.name)
        )
        finish()
    }
}
