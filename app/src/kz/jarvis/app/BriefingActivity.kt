package kz.jarvis.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Экран «Daily Briefing»: доклад на сегодня / завтра / неделю, источники
 * и озвучка. Данные — те же, что и у голосовой команды (календарь, напоминания,
 * заметки, погода), без дублирующей логики.
 */
class BriefingActivity : Activity() {

    private lateinit var page: LinearLayout
    private lateinit var tvState: TextView
    private var tts: TtsController? = null
    private var report: TextView? = null
    private var range = BriefingParse.Range.TODAY
    private var lastText: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_page)
        findViewById<TextView>(R.id.tvTitle).text = "DAILY BRIEFING"
        tvState = findViewById(R.id.tvState)
        page = findViewById(R.id.page)
        findViewById<android.widget.ImageView>(R.id.btnBack).setOnClickListener { finish() }

        tts = TtsController(this, { }).apply { enabled = Prefs.ttsOn(this@BriefingActivity) }

        buildStatic()
        refresh()
        maybeRequestCalendar()
    }

    override fun onResume() {
        super.onResume()
        refresh()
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

    private fun maybeRequestCalendar() {
        if (!CalendarStore.canRead(this)) {
            requestPermissions(
                arrayOf(
                    android.Manifest.permission.READ_CALENDAR,
                    android.Manifest.permission.WRITE_CALENDAR
                ),
                51
            )
        }
    }

    private fun buildStatic() {
        // переключатель периода
        val tabs = Ui.buttonRow(this)
        val today = Ui.button(this, "Сегодня", filled = true)
        val tomorrow = Ui.button(this, "Завтра")
        val week = Ui.button(this, "Неделя")
        fun select(r: BriefingParse.Range) {
            range = r
            today.background = styleButton(today, r == BriefingParse.Range.TODAY, true)
            tomorrow.background = styleButton(tomorrow, r == BriefingParse.Range.TOMORROW, false)
            week.background = styleButton(week, r == BriefingParse.Range.WEEK, false)
            refresh()
        }
        today.setOnClickListener { select(BriefingParse.Range.TODAY) }
        tomorrow.setOnClickListener { select(BriefingParse.Range.TOMORROW) }
        week.setOnClickListener { select(BriefingParse.Range.WEEK) }
        tabs.addView(today)
        tabs.addView(tomorrow)
        tabs.addView(week)
        page.addView(tabs)

        val actions = Ui.buttonRow(this)
        val speak = Ui.button(this, "Озвучить", filled = true)
        val again = Ui.button(this, "Обновить")
        val settings = Ui.button(this, "Настройки")
        speak.setOnClickListener {
            if (lastText.isBlank()) Ui.toast(this, "Доклад ещё собирается")
            else tts?.speak(Briefing.speakable(lastText))
        }
        again.setOnClickListener { refresh() }
        settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        actions.addView(speak)
        actions.addView(again)
        actions.addView(settings)
        page.addView(actions)
        page.addView(Ui.space(this, 10))

        val card = Ui.card(this)
        card.addView(Ui.title(this, "Доклад"))
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isFillViewport = false
        }
        val tv = Ui.body(this, "Собираю расписание…")
        tv.setTextIsSelectable(true)
        scroll.addView(tv)
        card.addView(scroll)
        page.addView(card)
        report = tv

        // источники
        val sources = Ui.card(this)
        sources.addView(Ui.title(this, "Источники"))
        sources.addView(sourceRow("Календарь Android", Prefs.briefingCalendar(this)) {
            Prefs.setBriefingCalendar(this, !Prefs.briefingCalendar(this)); refresh()
        })
        sources.addView(sourceRow("Напоминания Джарвиса", Prefs.briefingReminders(this)) {
            Prefs.setBriefingReminders(this, !Prefs.briefingReminders(this)); refresh()
        })
        sources.addView(sourceRow("Заметки и список покупок", Prefs.briefingNotes(this)) {
            Prefs.setBriefingNotes(this, !Prefs.briefingNotes(this)); refresh()
        })
        sources.addView(sourceRow("Погода", Prefs.briefingWeather(this)) {
            Prefs.setBriefingWeather(this, !Prefs.briefingWeather(this)); refresh()
        })
        sources.addView(sourceRow("Активные уведомления", Prefs.briefingNotifications(this)) {
            Prefs.setBriefingNotifications(this, !Prefs.briefingNotifications(this)); refresh()
        })
        page.addView(sources)

        val schedule = Ui.card(this)
        schedule.addView(Ui.title(this, "Автоматический доклад"))
        schedule.addView(Ui.body(this, "Утро: ${Prefs.briefingMorningTime(this)} · " +
            (if (Prefs.briefingMorning(this)) "включён" else "выключен")))
        schedule.addView(Ui.body(this, "Вечер: ${Prefs.briefingEveningTime(this)} · " +
            (if (Prefs.briefingEvening(this)) "включён" else "выключен")))
        schedule.addView(Ui.dim(this, "Тихие часы: " +
            if (Prefs.quietOn(this)) "${Prefs.quietFrom(this)}–${Prefs.quietTo(this)}" else "выключены"))
        schedule.addView(Ui.space(this, 6))
        val calRow = Ui.buttonRow(this)
        val calBtn = Ui.button(this, "Выбрать календарь")
        val testBtn = Ui.button(this, "Проверить сейчас")
        calBtn.setOnClickListener { chooseCalendar() }
        testBtn.setOnClickListener {
            Briefing.scheduleAll(this)
            Ui.toast(this, "Будильники проверены и переставлены")
        }
        calRow.addView(calBtn)
        calRow.addView(testBtn)
        schedule.addView(calRow)
        page.addView(schedule)

        page.addView(Ui.hint(this, "Скажите «Джарвис, что сегодня по плану», " +
            "«добавь встречу завтра в 15:00», «перенеси встречу на 18:00»."))
    }

    private fun styleButton(b: Button, active: Boolean, first: Boolean): android.graphics.drawable.Drawable {
        val g = android.graphics.drawable.GradientDrawable()
        g.cornerRadius = Ui.dp(this, 10).toFloat()
        g.setColor(getColor(if (active) R.color.cyan else R.color.panel_light))
        if (!active) g.setStroke(Ui.dp(this, 1), getColor(R.color.cyan_dim))
        b.setTextColor(getColor(if (active) R.color.bg else R.color.cyan_bright))
        return g
    }

    private fun sourceRow(title: String, on: Boolean, toggle: () -> Unit): LinearLayout {
        val row = Ui.row(this, title, if (on) "включён" else "выключен") { toggle() }
        return row
    }

    private fun chooseCalendar() {
        if (!CalendarStore.canRead(this)) {
            maybeRequestCalendar()
            return
        }
        val list = CalendarStore.calendars(this)
        if (list.isEmpty()) {
            Ui.toast(this, "В системе нет календарей")
            return
        }
        val names = list.map { "${it.name} (${it.account.ifBlank { "локальный" }})" }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Куда добавлять события")
            .setItems(names) { _, which ->
                Prefs.setCalendarId(this, list[which].id)
                Ui.toast(this, "Выбран календарь «${list[which].name}»")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun refresh() {
        tvState.text = "собираю…"
        Thread {
            val weather = if (Prefs.briefingWeather(this) && range != BriefingParse.Range.WEEK) {
                try { Weather.fetch("") } catch (e: Exception) { null }
            } else null
            val text = try {
                Briefing.compose(this, range, System.currentTimeMillis(), weather)
            } catch (e: Exception) {
                "Не смог собрать доклад, сэр: ${e.message?.take(120)}"
            }
            runOnUiThread {
                lastText = text
                report?.text = text
                tvState.text = when (range) {
                    BriefingParse.Range.TODAY -> "сегодня"
                    BriefingParse.Range.TOMORROW -> "завтра"
                    BriefingParse.Range.WEEK -> "неделя"
                }
            }
        }.start()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 51) refresh()
    }
}
