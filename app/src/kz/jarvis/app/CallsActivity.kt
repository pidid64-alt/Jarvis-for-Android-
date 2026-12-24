package kz.jarvis.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Экран «Calls»: журнал звонков из системы, пропущенные, выбор SIM и
 * повторный звонок одним касанием. Все данные — из настоящего журнала
 * звонков Android.
 */
class CallsActivity : Activity() {

    private lateinit var page: LinearLayout
    private lateinit var tvState: TextView
    private var tts: TtsController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_page)
        findViewById<TextView>(R.id.tvTitle).text = "CALLS"
        tvState = findViewById(R.id.tvState)
        page = findViewById(R.id.page)
        findViewById<android.widget.ImageView>(R.id.btnBack).setOnClickListener { finish() }
        tts = TtsController(this, { }).apply { enabled = Prefs.ttsOn(this@CallsActivity) }
        build()
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    override fun onDestroy() {
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun build() {
        page.removeAllViews()

        val actions = Ui.buttonRow(this)
        val missedBtn = Ui.button(this, "Пропущенные", filled = true)
        val logBtn = Ui.button(this, "Журнал системы")
        val permBtn = Ui.button(this, "Разрешения")
        missedBtn.setOnClickListener { speakMissed() }
        logBtn.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(
                    CallLog.Calls.CONTENT_URI, CallLog.Calls.CONTENT_TYPE
                ))
            } catch (e: Exception) {
                Ui.toast(this, "Системный журнал не открылся: ${e.message?.take(60)}")
            }
        }
        permBtn.setOnClickListener { askPermissions() }
        actions.addView(missedBtn)
        actions.addView(logBtn)
        actions.addView(permBtn)
        page.addView(actions)
        page.addView(Ui.space(this, 10))

        val simCard = Ui.card(this)
        simCard.addView(Ui.title(this, "SIM и звонки"))
        simCard.addView(Ui.body(this, SmartCall.simInfo(this)))
        simCard.addView(Ui.dim(this, "Перед звонком я называю контакт и номер, " +
            "после разговора — реальную длительность из журнала."))
        simCard.addView(Ui.space(this, 6))
        val simRow = Ui.buttonRow(this)
        val firstSim = Ui.button(this, if (Prefs.callSimFirst(this)) "Всегда первая SIM ✓" else "Всегда первая SIM")
        firstSim.setOnClickListener {
            Prefs.setCallSimFirst(this, !Prefs.callSimFirst(this))
            build()
        }
        val report = Ui.button(this, if (Prefs.callReport(this)) "Доклад после звонка ✓" else "Доклад после звонка")
        report.setOnClickListener {
            Prefs.setCallReport(this, !Prefs.callReport(this))
            build()
        }
        simRow.addView(firstSim)
        simRow.addView(report)
        simCard.addView(simRow)
        page.addView(simCard)

        val entries = SmartCall.log(this, 25)
        if (entries == null) {
            page.addView(Ui.hint(this, "Нет доступа к журналу звонков — нажмите «Разрешения»."))
            return
        }

        val todayStart = CalendarStore.startOfDay(System.currentTimeMillis())
        val missed = entries.filter { it.type == CallLog.Calls.MISSED_TYPE }
        val missedToday = missed.count { it.date >= todayStart }

        val stats = Ui.card(this)
        stats.addView(Ui.title(this, "Сегодня"))
        stats.addView(Ui.body(this, "Пропущенных: $missedToday · всего звонков: " +
            entries.count { it.date >= todayStart }))
        if (missed.isNotEmpty()) {
            val last = missed.first()
            stats.addView(Ui.body(this, "Последний пропущенный: ${last.name} — " +
                CalendarStore.timeText(last.date)))
            val row = Ui.buttonRow(this)
            val callBack = Ui.button(this, "Перезвонить ${last.name}", filled = true)
            callBack.setOnClickListener { dialBack(last.number, last.name) }
            row.addView(callBack)
            row.addView(Ui.space(this, 1))
            stats.addView(row)
        }
        page.addView(stats)

        val logCard = Ui.card(this)
        logCard.addView(Ui.title(this, "Журнал"))
        if (entries.isEmpty()) {
            logCard.addView(Ui.body(this, "Журнал звонков пуст."))
        }
        for (e in entries.take(20)) {
            val kind = when (e.type) {
                CallLog.Calls.MISSED_TYPE -> "пропущенный"
                CallLog.Calls.OUTGOING_TYPE -> "исходящий"
                CallLog.Calls.INCOMING_TYPE -> "входящий"
                CallLog.Calls.REJECTED_TYPE -> "отклонённый"
                else -> "звонок"
            }
            val dur = if (e.duration > 0) " · ${CallMatch.durationSpeech(e.duration)}" else ""
            logCard.addView(
                Ui.row(
                    this, e.name,
                    "$kind · ${CalendarStore.relativeDay(e.date)}, ${CalendarStore.timeText(e.date)}$dur"
                ) { dialBack(e.number, e.name) }
            )
        }
        page.addView(logCard)

        page.addView(Ui.hint(this, "Скажите «Джарвис, позвони маме», «позвони Ивану со второй сим», " +
            "«какие пропущенные звонки», «заверши звонок»."))
    }

    private fun dialBack(number: String, name: String) {
        if (number.isBlank()) {
            Ui.toast(this, "У этого звонка нет номера")
            return
        }
        val intent = SmartCall.callIntent(this, number, null)
        try {
            startActivity(intent)
            if (Prefs.ttsOn(this)) tts?.speak("Звоню $name.")
        } catch (e: Exception) {
            Ui.toast(this, "Не удалось позвонить: ${e.message?.take(60)}")
        }
    }

    private fun speakMissed() {
        if (Prefs.ttsOn(this)) {
            tts?.speak(SmartCall.logAnswer(this, "какие пропущенные звонки").reply)
        } else {
            Ui.toast(this, SmartCall.logAnswer(this, "какие пропущенные звонки").reply)
        }
        build()
    }

    private fun askPermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) need.add(android.Manifest.permission.READ_CALL_LOG)
        if (checkSelfPermission(android.Manifest.permission.CALL_PHONE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) need.add(android.Manifest.permission.CALL_PHONE)
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) need.add(android.Manifest.permission.READ_CONTACTS)
        if (need.isEmpty()) {
            Ui.toast(this, "Все нужные разрешения уже выданы")
            return
        }
        requestPermissions(need.toTypedArray(), 61)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 61) build()
    }
}
