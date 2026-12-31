package kz.jarvis.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView

/**
 * «Джарвис, оплати проезд» — подготовка оплаты в транспорте.
 *
 * Что делает по шагам:
 *  1. берёт геолокацию и (если есть сеть) адрес/остановку рядом;
 *  2. смотрит камерой на валидатор и просит модель прочитать пятизначный
 *     номер оплаты — другого способа узнать его нет, номер есть только в салоне;
 *  3. кладёт номер в буфер обмена и открывает приложение оплаты (Avtobys).
 *
 * Чего НЕ делает и не будет: не подтверждает платёж сам. Деньги списываются
 * только после нажатия человеком — так безопаснее, и это осознанное решение.
 */
class FareActivity : Activity() {

    companion object {
        private const val REQ_CAMERA = 72
        const val EXTRA_SAID = "fare_said"
        const val EXTRA_CODE = "fare_code"

        fun intent(c: Context, said: String, code: String? = null): Intent =
            Intent(c, FareActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_SAID, said)
                .putExtra(EXTRA_CODE, code)

        /**
         * Приложение оплаты: сначала запомненное, потом Avtobys по названию,
         * иначе любое с «автобус/транспорт/проезд» в названии.
         */
        fun findApp(c: Context): String? {
            val saved = Prefs.fareApp(c)
            if (saved.isNotBlank()) {
                val launch = c.packageManager.getLaunchIntentForPackage(saved)
                if (launch != null) return saved
            }
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = try {
                c.packageManager.queryIntentActivities(main, 0)
            } catch (e: Exception) {
                return null
            }
            var fallback: String? = null
            for (ri in apps) {
                val label = try {
                    ri.loadLabel(c.packageManager).toString()
                } catch (e: Exception) { "" }
                val pkg = ri.activityInfo.packageName
                if (pkg == c.packageName) continue
                if (label.lowercase().contains("avtobys") || label.lowercase().contains("автобис")) {
                    Prefs.setFareApp(c, pkg)
                    return pkg
                }
                if (fallback == null && Fare.appMatches(label)) fallback = pkg
            }
            if (fallback != null) {
                Prefs.setFareApp(c, fallback)
                return fallback
            }
            return null
        }

        /** Скопировать номер в буфер — из него вставляется в поле Avtobys. */
        fun copy(c: Context, code: String) {
            try {
                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Номер проезда", code))
            } catch (e: Exception) { }
        }
    }

    /** Все изменения экрана — только из главного потока. */
    private val main = Handler(Looper.getMainLooper())

    private lateinit var page: LinearLayout
    private lateinit var tvState: TextView
    private var code: String? = null
    /** Маршрут, прочитанный с этого кадра: старый маршрут подставлять нельзя. */
    private var route = ""
    private var said = ""
    /** Геолокация подгружается в фоне, поэтому адрес может появиться позже. */
    private var address: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_page)
        findViewById<TextView>(R.id.tvTitle).text = Fare.header()
        tvState = findViewById(R.id.tvState)
        page = findViewById(R.id.page)
        findViewById<android.widget.ImageView>(R.id.btnBack).setOnClickListener { finish() }

        said = intent.getStringExtra(EXTRA_SAID).orEmpty()
        // Номер берём только из сказанного или из свежего кадра. Прошлый номер
        // показываем отдельной кнопкой: иначе можно оплатить вчерашний автобус.
        code = intent.getStringExtra(EXTRA_CODE) ?: Fare.parseCode(said)

        build()
        loadAddress()
        if (code.isNullOrBlank()) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                shoot()
            } else {
                setState("Нужно разрешение на камеру")
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            }
        } else {
            // номер уже известен: сразу готовим оплату, камеру не дёргаем
            useCode(code!!, fromCamera = false)
        }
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
            setState("Без камеры номер не прочитать")
            say(
                "Без разрешения на камеру номер с валидатора не прочитать, сэр. " +
                    "Разрешите камеру в настройках Джарвиса или назовите цифры: " +
                    "«оплати проезд 4 5 2 1 7»."
            )
        }
    }

    // ------------------------------------------------------------- интерфейс

    private fun build() {
        page.removeAllViews()
        page.addView(Ui.title(this, "Оплата проезда"))
        page.addView(
            Ui.dim(this, "Геолокация → номер с валидатора → в Avtobys «Оплата» → «Номер»")
        )
        page.addView(Ui.space(this, 4))

        val geoCard = Ui.card(this)
        geoCard.addView(Ui.body(this, "Где вы: " + (address ?: "определяю…")))
        geoCard.addView(
            Ui.hint(
                this,
                "Координаты берутся у телефона. Адрес — из OpenStreetMap, если есть интернет."
            )
        )
        page.addView(geoCard)

        val codeCard = Ui.card(this)
        codeCard.addView(Ui.title(this, "Номер для оплаты"))
        codeCard.addView(
            Ui.body(
                this,
                if (code.isNullOrBlank()) "Пока не знаю: смотрю на валидатор камерой."
                else Fare.grouped(code!!)
            )
        )
        codeCard.addView(
            Ui.hint(
                this,
                "Номер есть только в салоне — на валидаторе или наклейке с QR-кодом. " +
                    "Назвать его можно и голосом: «оплати проезд 4 5 2 1 7»."
            )
        )
        page.addView(codeCard)

        val row1 = Ui.buttonRow(this)
        val copyBtn = Ui.button(this, "Скопировать номер", filled = true)
        copyBtn.setOnClickListener {
            val c = code
            if (c.isNullOrBlank()) {
                Ui.toast(this, "Номера пока нет — снимите валидатор или назовите цифры.")
            } else {
                copy(this, c)
                Ui.toast(this, "Номер ${Fare.grouped(c)} в буфере обмена.")
            }
        }
        row1.addView(copyBtn)
        val payBtn = Ui.button(this, "Открыть оплату")
        payBtn.setOnClickListener { openPay() }
        row1.addView(payBtn)
        page.addView(row1)

        val lastCode = Prefs.lastFareCode(this)
        if (lastCode.isNotBlank() && lastCode != code) {
            val rowLast = Ui.buttonRow(this)
            val lastBtn = Ui.button(this, "Прошлый номер ${Fare.grouped(lastCode)}")
            lastBtn.setOnClickListener {
                code = lastCode
                useCode(lastCode, fromCamera = false)
            }
            rowLast.addView(lastBtn)
            page.addView(rowLast)
        }

        val row2 = Ui.buttonRow(this)
        val camBtn = Ui.button(this, "Снять валидатор заново")
        camBtn.setOnClickListener { shoot() }
        row2.addView(camBtn)
        val mapBtn = Ui.button(this, "2ГИС: остановки рядом")
        mapBtn.setOnClickListener { open2Gis() }
        row2.addView(mapBtn)
        page.addView(row2)

        val stepsCard = Ui.card(this)
        stepsCard.addView(Ui.title(this, "Как оплатить в Avtobys"))
        for (line in Fare.steps()) stepsCard.addView(Ui.body(this, line))
        stepsCard.addView(Ui.hint(this, Fare.quickest()))
        stepsCard.addView(Ui.hint(this, Fare.successHint()))
        val autofillOn = Prefs.fareAutofill(this)
        val handsOn = AutoSend.enabled(this)
        stepsCard.addView(
            Ui.hint(
                this,
                when {
                    autofillOn && handsOn ->
                        "Автозаполнение включено: Джарвис сам откроет «Оплата» → «Номер» и " +
                            "впишет цифры. Платёж он не подтверждает — деньги уходят только " +
                            "после вашего нажатия."
                    autofillOn ->
                        "Чтобы Джарвис вписывал номер сам, включите «Джарвис — автоотправка» " +
                            "в настройках спец. возможностей (кнопка ниже). Платёж он всё равно " +
                            "не подтверждает — это всегда ваше нажатие."
                    else ->
                        "Джарвис платёж не подтверждает: деньги уходят только после вашего нажатия."
                }
            )
        )
        if (autofillOn && !handsOn) {
            val a11yRow = Ui.buttonRow(this)
            val a11yBtn = Ui.button(this, "Включить спец. возможности")
            a11yBtn.setOnClickListener { launch(AutoSend.openSettings(this)) }
            a11yRow.addView(a11yBtn)
            page.addView(a11yRow)
        }
        if (handsOn) {
            val tapRow = Ui.buttonRow(this)
            val tapBtn = Ui.button(this, "Проверить касание")
            tapBtn.setOnClickListener { testTouch() }
            tapRow.addView(tapBtn)
            page.addView(tapRow)
        }
        page.addView(stepsCard)
    }

    /**
     * Проверка «руки слушаются»: настоящее касание по этому же окну.
     *
     * Жмём по шапке нашего экрана — там нет ни кнопок, ни денег, поэтому
     * проверка безопасна. В журнал и на экран попадает ответ системы: так
     * видно, работает ли касание вообще, без чужих приложений и догадок.
     */
    private fun testTouch() {
        if (!AutoSend.enabled(this)) {
            Ui.toast(this, "Служба «Джарвис — автоотправка» выключена — касание невозможно.")
            return
        }
        val (w, h) = Hands.size()
        val x = w / 2
        val y = (h * 0.12f).toInt()
        setState("проверяю касание в ($x, $y)…")
        Thread {
            val ok = Hands.tap(x, y, 60)
            val report = Hands.lastReport.ifBlank { if (ok) "отправлено" else "не принято" }
            AutoLog.add(applicationContext, "руки: проверка касания ($x, $y) — $report")
            ui {
                setState(if (ok) "касание работает" else "касание не прошло")
                Ui.toast(
                    this,
                    if (ok) "Касание выполнено: $report. Экран $w×$h."
                    else "Касание не прошло: $report. Экран $w×$h. Проверьте, что служба включена."
                )
            }
        }.start()
    }

    /**
     * Обновить строку состояния. Раньше это делалось напрямую — и кадр с
     * камеры приходил в фоновом потоке, Android убивал процесс, а приложение
     * «перезапускалось» через пару секунд после открытия экрана.
     */
    private fun setState(text: String) = ui { if (::tvState.isInitialized) tvState.text = text }

    /** Живо ли ещё окно: после закрытия трогать его виджеты нельзя. */
    private fun alive() = !isFinishing && !isDestroyed

    /** Выполнить в главном потоке, если окно ещё живо. */
    private fun ui(block: () -> Unit) {
        val run = { if (alive() && ::page.isInitialized) block() }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else main.post(run)
    }

    // ------------------------------------------------------------ геолокация

    private fun loadAddress() {
        Thread {
            val fix = Geo.lastKnown(this) ?: return@Thread
            val addr = try { Geo.address(this, fix) } catch (e: Exception) { null }
            ui {
                address = addr ?: String.format(
                    java.util.Locale.US, "%.5f, %.5f", fix.lat, fix.lng
                )
                build()
            }
        }.start()
    }

    private fun open2Gis() {
        val fix = Geo.lastKnown(this)
        val url = if (fix != null) {
            String.format(java.util.Locale.US, "https://2gis.kz/geo/%.6f,%.6f", fix.lng, fix.lat)
        } else {
            "https://2gis.kz/"
        }
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    // --------------------------------------------------------------- камера

    private fun shoot() {
        setState("Смотрю на валидатор…")
        CameraShot.capture(this) { jpeg, error ->
            if (jpeg == null) {
                setState(error ?: "Кадр не получился, сэр.")
                return@capture
            }
            if (!alive()) return@capture
            setState("Читаю номер…")
            Thread {
                val raw = Vision.ask(this, jpeg, Fare.visionSystem(), Fare.visionQuestion())
                val found = Fare.parseCode(raw)
                val readRoute = Regex("маршрут\\s*№?\\s*(\\d{1,3})").find(raw.lowercase())
                    ?.groupValues?.get(1).orEmpty()
                ui {
                    route = readRoute
                    if (found == null) {
                        setState("Номер не разглядел.")
                        build()
                        say("Номер на валидаторе не разглядел, сэр. Поднесите телефон ближе " +
                            "или назовите пять цифр: «оплати проезд 4 5 2 1 7».")
                    } else {
                        useCode(found, fromCamera = true)
                    }
                }
            }.start()
        }
    }

    // --------------------------------------------------------------- оплата

    private fun useCode(value: String, fromCamera: Boolean) {
        if (!Fare.plausible(value)) {
            setState("Это не похоже на номер проезда: нужно пять цифр.")
            build()
            return
        }
        code = value
        Prefs.setLastFareCode(this, value)
        copy(this, value)
        build()
        val app = findApp(this)
        val routePart = if (route.isNotBlank()) "Маршрут $route. " else ""
        if (app == null) {
            setState("Приложение оплаты не найдено.")
            say(
                "${routePart}Номер ${Fare.spoken(value)} скопировал. " +
                    "Приложения оплаты на телефоне не вижу, сэр: поставьте Avtobys из Play Market."
            )
            return
        }
        // Руки Джарвиса: если служба спец. возможностей включена — сам зайду в
        // «Оплата» → «Номер» и впишу цифры. Подтверждение остаётся человеку.
        // Если служба выключена, честно говорим об этом: раньше Джарвис бодро
        // обещал «сам нажму», а кнопки не нажимались — и это выглядело как
        // поломка.
        val autofillOn = Prefs.fareAutofill(this)
        val handsOn = AutoSend.enabled(this)
        val auto = autofillOn && handsOn
        if (auto) FarePilot.start(app, value)

        setState(
            when {
                auto -> "Номер ${Fare.grouped(value)}. Открываю Avtobys и вписываю сам."
                autofillOn ->
                    "Номер ${Fare.grouped(value)} в буфере. Служба спец. возможностей " +
                        "выключена — кнопки нажать не могу."
                else ->
                    "Номер ${Fare.grouped(value)} в буфере. Автозаполнение выключено в настройках."
            }
        )
        val speech = when {
            auto ->
                "${routePart}Номер для оплаты: ${Fare.spoken(value)}. Открываю Avtobys: сам нажму " +
                    "«Оплата» и «Номер» и впишу цифры. Вам останется подтвердить платёж, сэр."
            autofillOn ->
                "${routePart}Номер для оплаты: ${Fare.spoken(value)}. Кнопки нажать не могу, сэр: " +
                    "служба «Джарвис — автоотправка» выключена. Включите её в спец. " +
                    "возможностях — и в следующий раз я всё сделаю сам. Пока номер в " +
                    "буфере: Avtobys → «Оплата» → «Номер» → вставьте."
            else ->
                "${routePart}Номер для оплаты: ${Fare.spoken(value)}. Автозаполнение выключено " +
                    "в настройках Джарвиса, поэтому кнопки нажимаете вы. Номер в буфере: " +
                    "Avtobys → «Оплата» → «Номер» → вставьте."
        }
        say(speech) {
            // голос отвечает в своём потоке: экран и запуск — из главного
            ui { openPay() }
        }
    }

    private fun openPay() {
        val pkg = findApp(this)
        if (pkg == null) {
            val market = Intent(
                Intent.ACTION_VIEW, Uri.parse("market://search?q=avtobys")
            )
            launch(market)
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) {
            setState("Не смог открыть приложение оплаты.")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        this.launch(launch)
    }

    private fun launch(i: Intent) {
        try {
            startActivity(i)
        } catch (e: Exception) {
            Ui.toast(this, "Не смог открыть: ${e.message?.take(60)}")
        }
    }

    /** Озвучка: тем же голосом, что и остальной Джарвис. */
    private fun say(text: String, onDone: () -> Unit = {}) {
        if (!Prefs.ttsOn(this)) {
            onDone()
            return
        }
        Speaker.once(applicationContext, text) { onDone() }
    }
}
