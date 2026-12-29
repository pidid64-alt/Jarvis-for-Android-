package kz.jarvis.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    companion object {
        const val EXTRA_OPEN_WIFI_SETUP = "open_wifi_setup"
        private const val REQ_OPEN_WIFI = 26
    }

    private lateinit var spProvider: Spinner
    private lateinit var tvProviderDesc: TextView
    private lateinit var etBaseUrl: EditText
    private lateinit var etKey: EditText
    private lateinit var tvKeyDesc: TextView
    private lateinit var etModel: EditText
    private lateinit var tvModelHint: TextView
    private lateinit var swTts: Switch
    private lateinit var swWake: Switch
    private lateinit var swNoise: Switch
    private lateinit var tvNoiseDesc: TextView
    private lateinit var spEnergy: Spinner
    private lateinit var tvEnergyDesc: TextView
    private lateinit var spSensitivity: Spinner
    private lateinit var tvSensitivityDesc: TextView
    private lateinit var tvBgStatus: TextView

    // --- голос ---
    private lateinit var spVoice: Spinner
    private lateinit var tvVoiceDesc: TextView
    private lateinit var spVoiceName: Spinner
    private lateinit var tvPitch: TextView
    private lateinit var sbPitch: SeekBar
    private lateinit var tvRate: TextView
    private lateinit var sbRate: SeekBar
    private lateinit var spEmotion: Spinner
    private lateinit var tvEmotionDesc: TextView
    private lateinit var swVoiceFx: Switch
    private lateinit var swClaudeApp: Switch
    private lateinit var tvClaudeDesc: TextView

    // --- непрерывный диалог и автоответчик ---
    private lateinit var swDialog: Switch
    private lateinit var swAuto: Switch
    private lateinit var tvAutoDesc: TextView
    private lateinit var btnNotifAccess: Button
    private lateinit var tvNotifDesc: TextView
    private lateinit var btnAutoDiag: Button
    private lateinit var btnAutoLog: Button
    private lateinit var btnAutoSend: Button
    private lateinit var tvAutoSendStatus: TextView
    private lateinit var swCallSim: Switch

    // --- восстановление интернета через Wi‑Fi без пароля ---
    private lateinit var swOpenWifi: Switch
    private lateinit var tvOpenWifiStatus: TextView
    private lateinit var btnOpenWifiScan: Button
    private lateinit var btnOpenWifiPanel: Button
    private var syncingOpenWifi = false
    private var openWifiReceiverRegistered = false

    private var tvFareStatus: TextView? = null
    private lateinit var swAutoScreen: Switch
    private lateinit var swAutoLoc: Switch
    private lateinit var swAutoVoice: Switch
    private lateinit var swScreenWatch: Switch
    private lateinit var etAutoRules: EditText

    /** Своя озвучка — чтобы дать послушать голос прямо в настройках. */
    private var tts: TtsController? = null

    /** Имена системных голосов в том же порядке, что и в списке выбора. */
    private var voiceNames: List<String> = listOf("")

    /** Провайдер, чьи настройки сейчас показаны в полях. */
    private var activeProvider: Providers.Provider? = null

    private val openWifiStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == OpenWifiService.ACTION_STATE_CHANGED) refreshOpenWifiStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        spProvider = findViewById(R.id.spProvider)
        tvProviderDesc = findViewById(R.id.tvProviderDesc)
        etBaseUrl = findViewById(R.id.etBaseUrl)
        etKey = findViewById(R.id.etKey)
        tvKeyDesc = findViewById(R.id.tvKeyDesc)
        etModel = findViewById(R.id.etModel)
        tvModelHint = findViewById(R.id.tvModelHint)
        swTts = findViewById(R.id.swTts)
        swWake = findViewById(R.id.swWake)
        swNoise = findViewById(R.id.swNoise)
        tvNoiseDesc = findViewById(R.id.tvNoiseDesc)
        spEnergy = findViewById(R.id.spEnergy)
        tvEnergyDesc = findViewById(R.id.tvEnergyDesc)
        spSensitivity = findViewById(R.id.spSensitivity)
        tvSensitivityDesc = findViewById(R.id.tvSensitivityDesc)
        tvBgStatus = findViewById(R.id.tvBgStatus)
        spVoice = findViewById(R.id.spVoice)
        tvVoiceDesc = findViewById(R.id.tvVoiceDesc)
        spVoiceName = findViewById(R.id.spVoiceName)
        tvPitch = findViewById(R.id.tvPitch)
        sbPitch = findViewById(R.id.sbPitch)
        tvRate = findViewById(R.id.tvRate)
        sbRate = findViewById(R.id.sbRate)
        spEmotion = findViewById(R.id.spEmotion)
        tvEmotionDesc = findViewById(R.id.tvEmotionDesc)
        swVoiceFx = findViewById(R.id.swVoiceFx)
        swClaudeApp = findViewById(R.id.swClaudeApp)
        tvClaudeDesc = findViewById(R.id.tvClaudeDesc)
        swDialog = findViewById(R.id.swDialog)
        swAuto = findViewById(R.id.swAuto)
        tvAutoDesc = findViewById(R.id.tvAutoDesc)
        btnNotifAccess = findViewById(R.id.btnNotifAccess)
        tvNotifDesc = findViewById(R.id.tvNotifDesc)
        btnAutoDiag = findViewById(R.id.btnAutoDiag)
        btnAutoLog = findViewById(R.id.btnAutoLog)
        btnAutoSend = findViewById(R.id.btnAutoSend)
        tvAutoSendStatus = findViewById(R.id.tvAutoSendStatus)
        swCallSim = findViewById(R.id.swCallSim)
        swOpenWifi = findViewById(R.id.swOpenWifi)
        tvOpenWifiStatus = findViewById(R.id.tvOpenWifiStatus)
        btnOpenWifiScan = findViewById(R.id.btnOpenWifiScan)
        btnOpenWifiPanel = findViewById(R.id.btnOpenWifiPanel)
        swAutoScreen = findViewById(R.id.swAutoScreen)
        swAutoLoc = findViewById(R.id.swAutoLoc)
        swAutoVoice = findViewById(R.id.swAutoVoice)
        swScreenWatch = findViewById(R.id.swScreenWatch)
        etAutoRules = findViewById(R.id.etAutoRules)

        setupEnergy()
        setupSensitivity()
        setupVoice()
        setupResearch()
        setupAssistantModes()
        setupExternalActions()
        setupOpenWifi()

        findViewById<ImageView>(R.id.btnBack).setOnClickListener { finish() }

        // --- провайдер ИИ ---
        spProvider.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, Providers.names()
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spProvider.setSelection(Providers.indexOf(Prefs.provider(this).id))
        showProvider(Prefs.provider(this))

        // Спиннер сообщает о выборе и при первой отрисовке — поэтому смотрим,
        // поменялся ли провайдер на самом деле.
        spProvider.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?, view: android.view.View?, pos: Int, id: Long
            ) {
                val chosen = Providers.ALL[pos]
                val prev = activeProvider
                when {
                    prev == null -> showProvider(chosen)
                    prev.id == chosen.id -> return
                    else -> {
                        saveFields(prev)   // настройки прежнего провайдера — в его слот
                        Prefs.setProvider(this@SettingsActivity, chosen.id)
                        showProvider(chosen)
                    }
                }
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        swTts.isChecked = Prefs.ttsOn(this)
        swWake.isChecked = Prefs.wakeOn(this)

        swTts.setOnCheckedChangeListener { _, checked -> Prefs.setTtsOn(this, checked) }

        // --- шумоподавление микрофона ---
        AudioFx.sync(this)
        swNoise.isChecked = Prefs.noiseSuppress(this)
        refreshNoiseStatus()
        swNoise.setOnCheckedChangeListener { _, checked ->
            Prefs.setNoiseSuppress(this, checked)
            AudioFx.sync(this)
            refreshNoiseStatus()
        }

        swWake.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    swWake.isChecked = false
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 21)
                    return@setOnCheckedChangeListener
                }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    swWake.isChecked = false
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 23)
                    return@setOnCheckedChangeListener
                }
                Prefs.setWakeOn(this, true)
                WakeWordService.start(this)
                Toast.makeText(this, "Скажите «Джарвис» — я услышу даже с закрытым приложением", Toast.LENGTH_LONG).show()
            } else {
                Prefs.setWakeOn(this, false)
                WakeWordService.stop(this)
            }
        }

        findViewById<Button>(R.id.btnCheckKey).setOnClickListener {
            val p = currentProvider()
            val key = etKey.text.toString().trim()
            val model = etModel.text.toString().trim()
            if (key.isEmpty() && !p.keyOptional) {
                Toast.makeText(this, "Вставьте ключ, сэр", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (model.isEmpty()) {
                Toast.makeText(this, "Впишите название модели, сэр", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveFields()
            Toast.makeText(this, "Проверяю ${p.name}…", Toast.LENGTH_SHORT).show()
            Thread {
                val err = Llm.ping(p, Prefs.baseUrl(this, p), key, model)
                runOnUiThread {
                    if (err == null) {
                        Toast.makeText(this, getString(R.string.key_ok, p.name), Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, getString(R.string.key_bad, err.take(120)), Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

        findViewById<Button>(R.id.btnContacts).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 22)
            } else {
                Toast.makeText(this, "Доступ уже есть ✔", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    safeStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }
            } else {
                Toast.makeText(this, "Уже разрешено ✔", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) {
                Toast.makeText(this, "Уже разрешено ✔", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:$packageName"))
            if (!safeStart(i)) safeStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }

        findViewById<Button>(R.id.btnExact).setOnClickListener {
            if (ReminderScheduler.exactAllowed(this)) {
                Toast.makeText(this, "Уже разрешено ✔", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (Build.VERSION.SDK_INT >= 31) {
                safeStart(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        .setData(Uri.parse("package:$packageName"))
                )
            } else {
                Toast.makeText(this, "На этой версии Android разрешение не требуется", Toast.LENGTH_SHORT).show()
            }
        }
        addNewSections()
    }

    override fun onStart() {
        super.onStart()
        try {
            val filter = IntentFilter(OpenWifiService.ACTION_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(openWifiStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(openWifiStateReceiver, filter)
            }
            openWifiReceiverRegistered = true
        } catch (_: Exception) { }
    }

    override fun onStop() {
        if (openWifiReceiverRegistered) {
            try { unregisterReceiver(openWifiStateReceiver) } catch (_: Exception) { }
            openWifiReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        swWake.isChecked = Prefs.wakeOn(this)
        swNoise.isChecked = Prefs.noiseSuppress(this)
        swCallSim.isChecked = Prefs.callSimFirst(this)
        refreshNoiseStatus()
        refreshAutoDesc()
        refreshAutoSendStatus()
        refreshFareStatus()
        refreshOpenWifiStatus()
        refreshBgStatus()
        if (Prefs.wakeOn(this)) WakeWordService.start(this)
        if (Prefs.openWifiOn(this)) OpenWifiService.start(this)
    }

    /** Строка-статус под переключателем: что реально работает на этом устройстве. */
    private fun refreshNoiseStatus() {
        tvNoiseDesc.text = when {
            !Prefs.noiseSuppress(this) ->
                getString(R.string.noise_desc) + "\n" + getString(R.string.noise_off)
            AudioFx.activeNames().isNotEmpty() ->
                getString(R.string.noise_desc) + "\n" +
                    getString(R.string.noise_working, AudioFx.activeNames().joinToString(", "))
            else ->
                getString(R.string.noise_desc) + "\n" + getString(R.string.noise_not_supported)
        }
    }

    private fun refreshBgStatus() {
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notif = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val overlay = Settings.canDrawOverlays(this)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val battery = pm.isIgnoringBatteryOptimizations(packageName)
        val exact = ReminderScheduler.exactAllowed(this)
        val listening = Prefs.wakeOn(this)

        fun mark(ok: Boolean) = if (ok) "✔" else "✖"
        tvBgStatus.text = buildString {
            append("${mark(listening)} ожидание слова «Джарвис»\n")
            append("${mark(mic)} микрофон\n")
            append("${mark(notif)} уведомления\n")
            append("${mark(overlay)} поверх других окон\n")
            append("${mark(battery)} без ограничений батареи\n")
            append("${mark(exact)} точные напоминания")
        }
    }

    private fun safeStart(i: Intent): Boolean = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
        true
    } catch (e: Exception) {
        Toast.makeText(this, "Не смог открыть системные настройки", Toast.LENGTH_SHORT).show()
        false
    }

    // ---------------------------------- непрерывный диалог и автоответчик

    private fun setupAssistantModes() {
        swDialog.isChecked = Prefs.followUp(this)
        swDialog.setOnCheckedChangeListener { _, checked ->
            Prefs.setFollowUp(this, checked)
            if (checked) {
                Toast.makeText(this, "Скажите «Джарвис» — и говорите дальше без повтора слова", Toast.LENGTH_LONG).show()
            }
        }

        swAuto.isChecked = Prefs.autoReply(this)
        swAutoScreen.isChecked = Prefs.autoReplyScreenOff(this)
        swAutoLoc.isChecked = Prefs.autoReplyLoc(this)
        swAutoVoice.isChecked = Prefs.autoReplyVoice(this)
        etAutoRules.setText(Prefs.autoReplyRules(this))
        etAutoRules.hint = getString(R.string.autoreply_rules_hint)
        swScreenWatch.isChecked = Prefs.screenWatch(this)
        swScreenWatch.setOnCheckedChangeListener { _, checked ->
            Prefs.setScreenWatch(this, checked)
            Toast.makeText(this, if (checked) "Просмотр экрана включён — нужен доступ «Джарвис — автоотправка»" else "Просмотр экрана выключен", Toast.LENGTH_LONG).show()
        }

        swAuto.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoReply(this, checked)
            refreshAutoDesc()
            if (!checked) return@setOnCheckedChangeListener
            // Джарвису самому нужно право показывать уведомления — иначе не видно,
            // что он ответил или почему не ответил (Android 13+)
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 25)
            }
            if (!AutoReplyService.isGranted(this)) {
                Toast.makeText(
                    this,
                    "Включил. Теперь в системном списке включите «Джарвис — автоответчик» (кнопка «Доступ к уведомлениям» ниже)",
                    Toast.LENGTH_LONG
                ).show()
            } else if (!AutoReplyService.contactsGranted(this)) {
                Toast.makeText(
                    this,
                    "Включил. Дайте ещё доступ к контактам (кнопка «Контакты» ниже) — иначе я не отличу своих от чужих",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        swAutoScreen.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoReplyScreenOff(this, checked)
            refreshAutoDesc()
        }
        swAutoVoice.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoReplyVoice(this, checked)
        }
        swAutoLoc.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoReplyLoc(this, checked)
            if (checked) {
                requestLocationIfNeeded()
            }
        }

        btnNotifAccess.setOnClickListener {
            safeStart(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        // Полная проверка: показывает ровно то, чего не хватает автоответчику.
        btnAutoDiag.setOnClickListener {
            val health = AutoReplyService.health(this)
            tvAutoDesc.text = getString(R.string.autoreply_desc) + "\n\n" + health
            Toast.makeText(this, health.replace("\n", " ").take(220), Toast.LENGTH_LONG).show()
        }

        // Журнал: что служба видела и что делала (подключение, сообщения, вердикты).
        // Это превращает «не работает» в конкретную строчку.
        btnAutoLog.setOnClickListener { showAutoLog() }

        refreshAutoDesc()
    }

    /** Музыка/видео и отправка в WhatsApp: системные доступы и настройка звонков. */
    private fun setupExternalActions() {
        refreshAutoSendStatus()

        btnAutoSend.setOnClickListener {
            safeStart(AutoSend.openSettings(this))
        }

        swCallSim.isChecked = Prefs.callSimFirst(this)
        swCallSim.setOnCheckedChangeListener { _, checked ->
            Prefs.setCallSimFirst(this, checked)
            val txt = if (checked) {
                "Звонки теперь всегда с первой SIM — системный вопрос больше не появится."
            } else {
                "При звонке система снова спросит, какой SIM звонить."
            }
            Toast.makeText(this, txt, Toast.LENGTH_LONG).show()
        }
    }

    // --------------------------------------------- публичный Wi‑Fi без пароля

    private fun setupOpenWifi() {
        refreshOpenWifiStatus()

        swOpenWifi.setOnCheckedChangeListener { _, checked ->
            if (syncingOpenWifi) return@setOnCheckedChangeListener
            if (checked) {
                // До согласия тумблер не считаем включённым.
                syncingOpenWifi = true
                swOpenWifi.isChecked = false
                syncingOpenWifi = false
                showOpenWifiWarning()
            } else {
                OpenWifiService.disable(this)
                refreshOpenWifiStatus()
                Toast.makeText(this, "Автоподключение к открытым сетям выключено", Toast.LENGTH_LONG).show()
            }
        }

        btnOpenWifiScan.setOnClickListener {
            if (!Prefs.openWifiOn(this)) {
                showOpenWifiWarning()
                return@setOnClickListener
            }
            if (!OpenWifiService.permissionsGranted(this)) {
                requestOpenWifiPermissions()
                return@setOnClickListener
            }
            if (!OpenWifiService.locationEnabled(this)) {
                Toast.makeText(
                    this,
                    "Включите геолокацию — Android скрывает без неё список Wi‑Fi",
                    Toast.LENGTH_LONG
                ).show()
                safeStart(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                return@setOnClickListener
            }
            OpenWifiService.scanNow(this)
            refreshOpenWifiStatus()
            // Резервное обновление: некоторые прошивки Android 13 не доставляют
            // локальный broadcast зарегистрированному NOT_EXPORTED receiver.
            tvOpenWifiStatus.postDelayed({ refreshOpenWifiStatus() }, 1_200L)
            Toast.makeText(this, "Проверяю открытые сети рядом…", Toast.LENGTH_SHORT).show()
        }

        btnOpenWifiPanel.setOnClickListener {
            val i = if (Build.VERSION.SDK_INT >= 29) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else {
                Intent(Settings.ACTION_WIFI_SETTINGS)
            }
            safeStart(i)
        }

        // Сюда ведут уведомление службы и голосовая команда настройки.
        if (intent.getBooleanExtra(EXTRA_OPEN_WIFI_SETUP, false)) {
            intent.removeExtra(EXTRA_OPEN_WIFI_SETUP)
            swOpenWifi.post {
                if (Prefs.openWifiOn(this)) OpenWifiService.scanNow(this)
                else showOpenWifiWarning()
            }
        }
    }

    private fun showOpenWifiWarning() {
        if (isFinishing) return
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.open_wifi_warning_title)
            .setMessage(R.string.open_wifi_warning)
            .setNegativeButton("Отмена") { _, _ -> refreshOpenWifiStatus() }
            .setPositiveButton(R.string.open_wifi_accept) { _, _ -> requestOpenWifiPermissions() }
            .setOnCancelListener { refreshOpenWifiStatus() }
            .show()
    }

    private fun requestOpenWifiPermissions() {
        val permissions = OpenWifiService.missingPermissions(this).toMutableList()
        // Уведомление показывает, какую сеть выбрал Джарвис, и даёт быстро
        // выключить режим. Сам поиск может работать и при отказе от уведомлений.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            permissions += Manifest.permission.POST_NOTIFICATIONS
        }
        if (permissions.isEmpty()) {
            enableOpenWifi()
        } else {
            requestPermissions(permissions.distinct().toTypedArray(), REQ_OPEN_WIFI)
        }
    }

    private fun enableOpenWifi() {
        if (!OpenWifiService.permissionsGranted(this)) {
            refreshOpenWifiStatus()
            Toast.makeText(
                this,
                "Без точной геолокации и доступа к устройствам поблизости Android не отдаёт список Wi‑Fi",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        Prefs.setOpenWifiOn(this, true)
        Prefs.setOpenWifiStatus(this, "Проверяю, есть ли у телефона интернет…")
        OpenWifiService.start(this)
        OpenWifiService.scanNow(this)
        refreshOpenWifiStatus()
        Toast.makeText(
            this,
            if (Build.VERSION.SDK_INT >= 29)
                "Включено. При первом найденном Wi‑Fi подтвердите системный запрос Android один раз."
            else
                "Включено. При потере интернета Джарвис подключится к открытой сети сам.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun refreshOpenWifiStatus() {
        if (!::swOpenWifi.isInitialized) return
        syncingOpenWifi = true
        swOpenWifi.isChecked = Prefs.openWifiOn(this)
        syncingOpenWifi = false
        tvOpenWifiStatus.text = OpenWifiService.status(this)
    }

    /** Статус сервиса автоотправки (спец. возможности). */
    private fun refreshAutoSendStatus() {
        tvAutoSendStatus.text = if (AutoSend.enabled(this)) {
            getString(R.string.auto_send_on)
        } else {
            getString(R.string.auto_send_off)
        }
    }

    /** Показывает последние строки журнала автоответчика в окне. */
    private fun showAutoLog() {
        AutoLog.attach(this)
        val body = AutoLog.tail(150)
        val pad = (14 * resources.displayMetrics.density).toInt()
        val tv = TextView(this).apply {
            text = "Каждый шаг службы: подключение, пришедшие сообщения, " +
                "почему пропущены, что ответил. Откройте ПОСЛЕ того, как кто-нибудь " +
                "напишет вам в мессенджер.\n\n" + body
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFDFDFDF.toInt())
            setPadding(pad, pad, pad, pad)
        }
        val sv = android.widget.ScrollView(this).apply {
            addView(tv)
            setPadding(pad, pad / 3, pad, pad / 3)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.autoreply_log_button)
            .setView(sv)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun requestLocationIfNeeded() {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED && coarse == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Доступ к геолокации есть ✔", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ), 24
            )
        } else {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 24)
        }
    }

    /** Что реально мешает/помогает автоответчику — карточка с честным статусом. */
    private fun refreshAutoDesc() {
        val base = getString(R.string.autoreply_desc)
        val extra = StringBuilder()
        if (!Prefs.autoReply(this)) {
            extra.append("\n\nАвтоответчик выключен. Скажите «включи автоответ» или включите переключатель выше.")
        } else {
            fun line(ok: Boolean, okText: String, badText: String) {
                extra.append("\n").append(if (ok) "✔ " else "✖ ").append(if (ok) okText else badText)
            }
            line(
                Llm.ready(this),
                "провайдер ИИ настроен",
                "нет ключа ИИ — ответы некому сочинять (Настройки → Провайдер ИИ)"
            )
            line(
                AutoReplyService.isGranted(this),
                "доступ к уведомлениям выдан",
                "нет «доступа к уведомлениям» — включите «Джарвис — автоответчик» в системном списке"
            )
            line(
                AutoReplyService.contactsGranted(this),
                "доступ к контактам есть",
                "нет доступа к контактам — не отличаю своих от чужих (кнопка «Контакты» ниже)"
            )
            line(
                Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
                "свои уведомления вижу",
                "мои уведомления запрещены — не покажу, что ответил или почему не ответил"
            )
            extra.append("\nОтвечаю ")
                .append(
                    if (Prefs.autoReplyScreenOff(this)) {
                        "только при выключенном экране (проверка: погасите экран)."
                    } else {
                        "и при включённом экране."
                    }
                )
            if (Prefs.autoReplyLoc(this) &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
            ) {
                extra.append("\n⚠ Геолокация включена, но разрешение не выдано — «где ты» будет без адреса.")
            }
            if (!Prefs.autoReplyRules(this).isBlank()) {
                extra.append("\nПравил: ").append(Prefs.autoReplyRules(this).lines().size)
            }
            extra.append("\n\nНе отвечает? Нажмите «Проверить, почему не отвечает» — скажу точно.")
        }
        tvAutoDesc.text = base.toString() + extra
        tvNotifDesc.text = if (AutoReplyService.isGranted(this)) {
            getString(R.string.autoreply_notif_access_ok)
        } else {
            getString(R.string.autoreply_notif_access_bad)
        }
    }

    // ------------------------------------------------------- провайдер ИИ

    private fun currentProvider(): Providers.Provider = activeProvider
        ?: Providers.ALL[spProvider.selectedItemPosition.coerceIn(0, Providers.ALL.lastIndex)]

    /** Заполняет поля под выбранного провайдера. */
    private fun showProvider(p: Providers.Provider) {
        activeProvider = p
        val customUrl = Prefs.baseUrl(this, p)
        etBaseUrl.setText(if (customUrl == p.baseUrl) "" else customUrl)
        etBaseUrl.hint = p.baseUrl
        etKey.setText(Prefs.apiKey(this, p))
        etKey.hint = p.keyExample.ifEmpty { "ключ не требуется" }
        etModel.setText(Prefs.model(this, p))
        etModel.hint = p.defaultModel.ifEmpty { "например: llama3.2" }
        tvProviderDesc.text = p.description()
        tvKeyDesc.text = if (p.keyOptional) {
            "Ключ не нужен — модель работает на вашем устройстве или в вашей сети."
        } else {
            "Ключ хранится только на телефоне. Получить: ${p.keyUrl}"
        }
        tvModelHint.text = if (p.models.isEmpty()) {
            "Впишите название модели, которое отдаёт ваш сервер."
        } else {
            "Можно вписать любую: ${p.models.joinToString(", ")}"
        }
    }

    /** Сохраняет то, что сейчас в полях, для выбранного провайдера. */
    private fun saveFields(p: Providers.Provider = currentProvider()) {
        Prefs.setApiKey(this, etKey.text.toString(), p)
        Prefs.setModel(this, etModel.text.toString(), p)
        Prefs.setBaseUrl(this, etBaseUrl.text.toString(), p)
    }

    override fun onPause() {
        saveFields()
        Prefs.setAutoReplyRules(this, etAutoRules.text.toString())
        super.onPause()
    }

    // ---------------------------------------------------------- расход батареи

    private fun setupEnergy() {
        spEnergy.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            Energy.Mode.values().map { it.title }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spEnergy.setSelection(Prefs.energyMode(this).id)
        refreshEnergyDesc()
        spEnergy.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val chosen = Energy.Mode.byId(pos)
                if (chosen == Prefs.energyMode(this@SettingsActivity)) return
                Prefs.setEnergyMode(this@SettingsActivity, chosen)
                refreshEnergyDesc()
                WakeWordService.energyChanged(this@SettingsActivity)
                OpenWifiService.energyChanged(this@SettingsActivity)
                Toast.makeText(
                    this@SettingsActivity,
                    "Режим батареи: ${chosen.title.lowercase()}",
                    Toast.LENGTH_SHORT
                ).show()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun refreshEnergyDesc() {
        tvEnergyDesc.text = getString(R.string.energy_desc) + "\n\n" + Prefs.energyMode(this).hint
    }

    // ------------------------------------------- слышимость слова «Джарвис»

    private fun setupSensitivity() {
        spSensitivity.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            Energy.Sensitivity.values().map { it.title }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spSensitivity.setSelection(Prefs.wakeSensitivity(this).id)
        refreshSensitivityDesc()
        spSensitivity.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val chosen = Energy.Sensitivity.byId(pos)
                if (chosen == Prefs.wakeSensitivity(this@SettingsActivity)) return
                Prefs.setWakeSensitivity(this@SettingsActivity, chosen)
                refreshSensitivityDesc()
                WakeWordService.energyChanged(this@SettingsActivity)
                Toast.makeText(
                    this@SettingsActivity,
                    "Слышимость: ${chosen.title.lowercase()}",
                    Toast.LENGTH_SHORT
                ).show()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun refreshSensitivityDesc() {
        tvSensitivityDesc.text = getString(R.string.sensitivity_desc) + "\n\n" +
            Prefs.wakeSensitivity(this).hint
    }

    // ------------------------------------------------------------------ голос

    private fun setupVoice() {
        spVoice.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, VoiceProfile.names()
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spVoice.setSelection(VoiceProfile.indexOf(Prefs.voiceId(this)))
        tvVoiceDesc.text = Prefs.voiceProfile(this).hint

        spVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val chosen = VoiceProfile.ALL[pos]
                if (chosen.id == Prefs.voiceId(this@SettingsActivity)) {
                    tvVoiceDesc.text = chosen.hint
                    return
                }
                Prefs.setVoiceId(this@SettingsActivity, chosen.id)
                Prefs.setVoiceName(this@SettingsActivity, "")
                Voice.changed()
                tvVoiceDesc.text = chosen.hint
                showTone()
                fillVoiceNames()
                tts?.refresh()
                speakSample()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        showTone()
        setupEmotion()
        sbPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                Prefs.setVoicePitch(this@SettingsActivity, VoiceProfile.PITCH_MIN + value / 100f)
                Voice.changed()
                labelTone()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                tts?.refresh()
                speakSample()
            }
        })
        sbRate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                Prefs.setVoiceRate(this@SettingsActivity, VoiceProfile.RATE_MIN + value / 100f)
                Voice.changed()
                labelTone()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                tts?.refresh()
                speakSample()
            }
        })

        swVoiceFx.isChecked = Prefs.voiceFx(this)
        swVoiceFx.setOnCheckedChangeListener { _, checked ->
            Prefs.setVoiceFx(this, checked)
            Voice.syncFx(this)
            Voice.changed()
            if (checked && !Voice.fxWorks()) {
                Toast.makeText(this, "Прошивка не дала эффект эха, сэр", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnVoiceTest).setOnClickListener {
            tts?.refresh()
            speakSample()
        }

        // движок TTS поднимается не мгновенно — список голосов заполняем по готовности
        tts = TtsController(this, { }, { runOnUiThread { fillVoiceNames() } })
    }

    /**
     * Эмоции в речи: выключены / слегка / выразительно.
     * Переключение сразу слышно — произносим фразу-демонстрацию.
     */
    private fun setupEmotion() {
        spEmotion.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, Emotion.Level.values().map { it.title }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spEmotion.setSelection(Prefs.expression(this).id)
        tvEmotionDesc.text = Prefs.expression(this).hint
        spEmotion.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val level = Emotion.Level.values().getOrElse(pos) { Emotion.Level.DEFAULT }
                tvEmotionDesc.text = level.hint
                if (level == Prefs.expression(this@SettingsActivity)) return
                Prefs.setExpression(this@SettingsActivity, level)
                tts?.refresh()
                speakSample()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun showTone() {
        sbPitch.progress = ((Prefs.voicePitch(this) - VoiceProfile.PITCH_MIN) * 100).toInt()
            .coerceIn(0, sbPitch.max)
        sbRate.progress = ((Prefs.voiceRate(this) - VoiceProfile.RATE_MIN) * 100).toInt()
            .coerceIn(0, sbRate.max)
        labelTone()
    }

    private fun labelTone() {
        tvPitch.text = getString(R.string.voice_pitch, fmt(Prefs.voicePitch(this)))
        tvRate.text = getString(R.string.voice_rate, fmt(Prefs.voiceRate(this)))
    }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.2f", v)

    private fun speakSample() {
        if (!Prefs.ttsOn(this)) {
            Toast.makeText(this, "Озвучка выключена — включите «Голосовые ответы»", Toast.LENGTH_SHORT).show()
            return
        }
        // фраза-демонстрация: спокойствие, радость, вопрос, предупреждение, ирония
        tts?.speak(Emotion.demoText(Prefs.expression(this)))
    }

    /** Заполняет список системных голосов телефона. */
    private fun fillVoiceNames() {
        val pairs = tts?.systemVoices() ?: listOf("" to "Авто — Джарвис выберет сам")
        voiceNames = pairs.map { it.first }
        spVoiceName.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, pairs.map { it.second }
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        val saved = Prefs.voiceName(this)
        spVoiceName.setSelection(voiceNames.indexOf(saved).coerceAtLeast(0))
        spVoiceName.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val name = voiceNames.getOrElse(pos) { "" }
                if (name == Prefs.voiceName(this@SettingsActivity)) return
                Prefs.setVoiceName(this@SettingsActivity, name)
                Voice.changed()
                tts?.refresh()
                speakSample()
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    // ------------------------------------------------- поиск и презентации

    private fun setupResearch() {
        swClaudeApp.isChecked = Prefs.claudeApp(this)
        refreshClaudeDesc()
        swClaudeApp.setOnCheckedChangeListener { _, checked ->
            Prefs.setClaudeApp(this, checked)
            refreshClaudeDesc()
        }
        findViewById<Button>(R.id.btnOpenDeck).setOnClickListener {
            Toast.makeText(this, DeckFile.openLast(this), Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshClaudeDesc() {
        val app = if (ClaudeBridge.installed(this)) "Приложение Claude найдено на телефоне."
        else "Приложения Claude нет — открою claude.ai в браузере."
        val api = if (Llm.claude(this) != null) "Ключ Anthropic указан: могу работать и без приложения."
        else "Ключа Anthropic нет — материал уйдёт в приложение или на сайт."
        tvClaudeDesc.text = getString(R.string.claude_app_desc) + "\n" + app + " " + api
    }

    override fun onDestroy() {
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            21 -> if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                swWake.isChecked = true
            }
            22 -> if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Доступ к контактам выдан ✔", Toast.LENGTH_SHORT).show()
            }
            23 -> if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                Prefs.setWakeOn(this, true)
                WakeWordService.start(this)
                swWake.isChecked = true
            } else {
                Toast.makeText(this, "Без микрофона голосовая активация невозможна", Toast.LENGTH_LONG).show()
            }
            24 -> if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                Toast.makeText(this, "Доступ к геолокации выдан ✔", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Геолокация не выдана — «где ты» будет без адреса", Toast.LENGTH_LONG).show()
            }
            25 -> if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Уведомления Джарвиса теперь видны ✔", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    this,
                    "Без разрешения на уведомления вы не увидите, что я ответил или почему не ответил",
                    Toast.LENGTH_LONG
                ).show()
            }
            REQ_OPEN_WIFI -> {
                if (OpenWifiService.permissionsGranted(this)) {
                    enableOpenWifi()
                } else {
                    Prefs.setOpenWifiOn(this, false)
                    Toast.makeText(
                        this,
                        "Автоподключение не включено: разрешите точную геолокацию и устройства поблизости",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        refreshBgStatus()
        refreshAutoDesc()
        refreshOpenWifiStatus()
    }

    // -------------------------------------------- новые разделы и настройки

    /**
     * Настройки новых возможностей: доклад, звонки, анализ экрана, сеть.
     * Собираются кодом, чтобы не дублировать одинаковые блоки в layout.
     */
    private fun addNewSections() {
        val root = findViewById<LinearLayout>(R.id.settingsRoot) ?: return

        // --- переходы в новые экраны
        val nav = Ui.card(this)
        nav.addView(Ui.title(this, "Новые разделы"))
        nav.addView(Ui.dim(this, "Планы, звонки, сеть Джарвисов и анализ экрана — " +
            "всё доступно и голосом, и с этих экранов."))
        val navRow = Ui.buttonRow(this)
        val bBrief = Ui.button(this, "Планы")
        val bCalls = Ui.button(this, "Звонки")
        val bNet = Ui.button(this, "Сеть")
        val bScreen = Ui.button(this, "Экран")
        bBrief.setOnClickListener { startActivity(Intent(this, BriefingActivity::class.java)) }
        bCalls.setOnClickListener { startActivity(Intent(this, CallsActivity::class.java)) }
        bNet.setOnClickListener { startActivity(Intent(this, NetworkActivity::class.java)) }
        bScreen.setOnClickListener { startActivity(Intent(this, ScreenAnalysisActivity::class.java)) }
        navRow.addView(bBrief)
        navRow.addView(bCalls)
        navRow.addView(bNet)
        navRow.addView(bScreen)
        nav.addView(navRow)
        root.addView(nav)

        // --- ежедневный доклад
        val brief = Ui.card(this)
        brief.addView(Ui.title(this, "Ежедневный доклад"))
        brief.addView(Ui.dim(this, "Утренний доклад — планы на день, вечерний — на завтра. " +
            "Тихие часы выключают голос, доклад остаётся в уведомлении."))

        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val etMorning = timeField(Prefs.briefingMorningTime(this))
        val etEvening = timeField(Prefs.briefingEveningTime(this))
        times.addView(labelled("Утро", etMorning))
        times.addView(labelled("Вечер", etEvening))
        brief.addView(times)

        brief.addView(toggleRow("Утренний доклад", Prefs.briefingMorning(this)) { on ->
            Prefs.setBriefingMorning(this, on)
            Briefing.scheduleAll(this)
        })
        brief.addView(toggleRow("Вечерний доклад", Prefs.briefingEvening(this)) { on ->
            Prefs.setBriefingEvening(this, on)
            Briefing.scheduleAll(this)
        })
        brief.addView(toggleRow("Озвучивать доклад", Prefs.briefingVoice(this)) { on ->
            Prefs.setBriefingVoice(this, on)
        })
        brief.addView(toggleRow("Погода в докладе", Prefs.briefingWeather(this)) { on ->
            Prefs.setBriefingWeather(this, on)
        })
        brief.addView(toggleRow("Календарь в докладе", Prefs.briefingCalendar(this)) { on ->
            Prefs.setBriefingCalendar(this, on)
        })
        brief.addView(toggleRow("Напоминания в докладе", Prefs.briefingReminders(this)) { on ->
            Prefs.setBriefingReminders(this, on)
        })
        brief.addView(toggleRow("Заметки в докладе", Prefs.briefingNotes(this)) { on ->
            Prefs.setBriefingNotes(this, on)
        })
        brief.addView(toggleRow("Активные уведомления в докладе", Prefs.briefingNotifications(this)) { on ->
            Prefs.setBriefingNotifications(this, on)
        })

        val quiet = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val etQuietFrom = timeField(Prefs.quietFrom(this))
        val etQuietTo = timeField(Prefs.quietTo(this))
        quiet.addView(labelled("Тихие часы с", etQuietFrom))
        quiet.addView(labelled("до", etQuietTo))
        brief.addView(quiet)
        brief.addView(toggleRow("Тихие часы включены", Prefs.quietOn(this)) { on ->
            Prefs.setQuietOn(this, on)
        })

        val saveBrief = Ui.button(this, "Сохранить время и переставить будильники", filled = true)
        saveBrief.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        saveBrief.setOnClickListener {
            val m = etMorning.text.toString().trim()
            val e = etEvening.text.toString().trim()
            val qf = etQuietFrom.text.toString().trim()
            val qt = etQuietTo.text.toString().trim()
            if (BriefingParse.minuteOfDay(m) == null || BriefingParse.minuteOfDay(e) == null) {
                Toast.makeText(this, "Время пишите как 07:30", Toast.LENGTH_LONG).show()
            } else {
                Prefs.setBriefingMorningTime(this, m)
                Prefs.setBriefingEveningTime(this, e)
                if (BriefingParse.minuteOfDay(qf) != null && BriefingParse.minuteOfDay(qt) != null) {
                    Prefs.setQuietFrom(this, qf)
                    Prefs.setQuietTo(this, qt)
                }
                Briefing.scheduleAll(this)
                Toast.makeText(this, "Будильники доклада обновлены", Toast.LENGTH_SHORT).show()
            }
        }
        brief.addView(saveBrief)
        brief.addView(Ui.dim(this, "Календарь: события читаются и создаются через " +
            "системный CalendarContract. Разрешения — «Календарь»."))
        val calBtn = Ui.button(this, "Разрешения календаря")
        calBtn.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        calBtn.setOnClickListener {
            requestPermissions(
                arrayOf(
                    android.Manifest.permission.READ_CALENDAR,
                    android.Manifest.permission.WRITE_CALENDAR
                ),
                53
            )
        }
        brief.addView(calBtn)
        root.addView(brief)

        // --- звонки
        val calls = Ui.card(this)
        calls.addView(Ui.title(this, "Умные звонки"))
        calls.addView(toggleRow("Докладывать о завершённом звонке", Prefs.callReport(this)) { on ->
            Prefs.setCallReport(this, on)
        })
        calls.addView(toggleRow("Назвать контакт и номер перед звонком", Prefs.callShowTarget(this)) { on ->
            Prefs.setCallShowTarget(this, on)
        })
        calls.addView(Ui.dim(this, SmartCall.simInfo(this)))
        val endPerm = Ui.button(this, "Разрешение «Управление звонками»")
        endPerm.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        endPerm.setOnClickListener {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                requestPermissions(
                    arrayOf(android.Manifest.permission.ANSWER_PHONE_CALLS), 45
                )
            } else {
                Toast.makeText(this, "На этом Android завершение звонка недоступно", Toast.LENGTH_LONG).show()
            }
        }
        calls.addView(endPerm)
        root.addView(calls)

        // --- анализ экрана
        val screen = Ui.card(this)
        screen.addView(Ui.title(this, "Анализ экрана"))
        screen.addView(toggleRow("Отправлять снимок экрана в ИИ", Prefs.screenSendImage(this)) { on ->
            Prefs.setScreenSendImage(this, on)
        })
        screen.addView(Ui.dim(this, Vision.providerHint(this)))
        screen.addView(Ui.dim(this, "Снимок делается только по команде и только после системного " +
            "разрешения MediaProjection. Защищённые окна система не отдаёт."))
        root.addView(screen)

        // --- сеть
        val net = Ui.card(this)
        net.addView(Ui.title(this, "Сеть Джарвисов"))
        val etName = EditText(this).apply {
            setText(Prefs.netDeviceName(this@SettingsActivity))
            setTextColor(getColor(R.color.text_main))
            textSize = 14f
        }
        val etPort = EditText(this).apply {
            setText(Prefs.netPort(this@SettingsActivity).toString())
            setTextColor(getColor(R.color.text_main))
            textSize = 14f
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        net.addView(labelled("Имя устройства", etName))
        net.addView(labelled("Порт узла", etPort))
        net.addView(toggleRow("Делиться состоянием (заряд, сеть)", Prefs.netShareStatus(this)) { on ->
            Prefs.setNetShareStatus(this, on)
        })
        net.addView(toggleRow("Разрешать просьбы: сигнал, фонарик", Prefs.netAllowActions(this)) { on ->
            Prefs.setNetAllowActions(this, on)
        })
        net.addView(toggleRow("Полное управление: любые команды по сети", Prefs.netFullControl(this)) { on ->
            Prefs.setNetFullControl(this, on)
        })
        net.addView(Ui.hint(this, "Полное управление позволяет подключённому телефону выполнять у вас " +
            "ЛЮБЫЕ команды — не только «заряд» и «фонарик», а всё, что умеет Джарвис: " +
            "звонки, сообщения, будильники. Работает только для устройств, которые вы " +
            "сами подключили по коду. Выключите, если не доверяете второму телефону."))
        val saveNet = Ui.button(this, "Сохранить настройки сети", filled = true)
        saveNet.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        saveNet.setOnClickListener {
            val port = etPort.text.toString().trim().toIntOrNull()
            if (port != null && port in 1024..65535) {
                Prefs.setNetPort(this, port)
                Prefs.setNetDeviceName(this, etName.text.toString())
                Toast.makeText(this, "Сохранено. Перезапустите узел, если он работает", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Порт от 1024 до 65535", Toast.LENGTH_LONG).show()
            }
        }
        net.addView(saveNet)
        net.addView(Ui.dim(this, "Работает только в локальной сети. Все сообщения шифруются " +
            "AES-256-GCM, подключение — по одноразовому коду и подтверждению на двух устройствах."))
        root.addView(net)

        addCallSection(root)
        addFareSection(root)
        addUpdateSection(root)
    }

    // ------------------------------------------------- звонки WhatsApp

    /**
     * Входящие звонки WhatsApp: «сэр, вам звонит мама. Ответить?» — дальше
     * «ответить», «отклонить» или «положи звонок». Трубку без слова человека
     * Джарвис не трогает.
     */
    private fun addCallSection(root: LinearLayout) {
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Звонки в WhatsApp"))
        card.addView(Ui.dim(this, "Когда звонят, Джарвис говорит: «Сэр, вам звонит мама. " +
            "Ответить?» Скажите «Джарвис, ответь» — он нажмёт «Ответить», «отклони» — " +
            "сбросит, а во время разговора «положи звонок» — завершит его."))
        card.addView(toggleRow("Объявлять входящие звонки", Prefs.callAnnounce(this)) { on ->
            Prefs.setCallAnnounce(this, on)
        })
        val hands = AutoSend.enabled(this)
        card.addView(Ui.hint(this, if (hands)
            "Служба спец. возможностей включена — кнопки звонка нажимаются сами."
        else
            "Служба спец. возможностей выключена: объявить звонок Джарвис сможет, " +
                "а трубку придётся взять вам."))
        if (!hands) {
            val open = Ui.button(this, "Включить спец. возможности")
            open.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            open.setOnClickListener {
                try {
                    startActivity(AutoSend.openSettings(this))
                } catch (e: Exception) {
                    Toast.makeText(this, "Не смог открыть настройки", Toast.LENGTH_SHORT).show()
                }
            }
            card.addView(open)
        }
        root.addView(card)
    }

    // ------------------------------------------------------------ оплата проезда

    /**
     * Оплата проезда: «пусть Джарвис всё сделает, я только кнопку».
     *
     * Кнопки в чужом приложении Android разрешает нажимать только службе
     * спец. возможностей — та же, что жмёт «Отправить» в WhatsApp. Поэтому
     * отдельной галочки в системе не нужно.
     */
    private fun addFareSection(root: LinearLayout) {
        val fare = Ui.card(this)
        fare.addView(Ui.title(this, "Оплата проезда"))
        fare.addView(Ui.dim(this, "По команде «оплати проезд» Джарвис открывает Avtobys, " +
            "сам заходит в «Оплата» → «Номер» и вписывает пять цифр с валидатора. " +
            "Подтверждение платежа он не нажимает никогда — деньги двигаете вы."))
        fare.addView(toggleRow("Заполнять номер в Avtobys сам", Prefs.fareAutofill(this)) { on ->
            Prefs.setFareAutofill(this, on)
            refreshFareStatus()
        })
        val status = Ui.dim(this, fareStatusText())
        tvFareStatus = status
        fare.addView(status)
        val open = Ui.button(this, "Открыть спец. возможности")
        open.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        open.setOnClickListener {
            try {
                startActivity(AutoSend.openSettings(this))
            } catch (e: Exception) {
                Toast.makeText(this, "Не смог открыть настройки", Toast.LENGTH_SHORT).show()
            }
        }
        fare.addView(open)
        val fareTest = Ui.button(this, "Проверить автозаполнение")
        fareTest.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        fareTest.setOnClickListener { testFarePilot() }
        fare.addView(fareTest)
        val fareLog = Ui.button(this, "Журнал оплаты")
        fareLog.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        fareLog.setOnClickListener { showFareLog() }
        fare.addView(fareLog)
        fare.addView(Ui.hint(this, "Служба смотрит на экран Avtobys только во время оплаты: " +
            "вне команды «оплати проезд» она этот экран не читает и ничего не сохраняет. " +
            "Если автозаполнение встало на каком-то шаге — «Журнал оплаты» покажет, " +
            "какие кнопки Джарвис видел и что нажал."))
        root.addView(fare)
    }

    /**
     * Проба автозаполнения без автобуса: открывает приложение оплаты и
     * подставляет тестовый номер. Нужна, чтобы проверить руки Джарвиса дома,
     * а не в салоне, и увидеть причину в «Журнале оплаты».
     */
    private fun testFarePilot() {
        val pkg = FareActivity.findApp(this)
        if (pkg == null) {
            Toast.makeText(this, "Приложение оплаты на телефоне не найдено", Toast.LENGTH_LONG).show()
            return
        }
        if (!AutoSend.enabled(this)) {
            Toast.makeText(this, "Сначала включите «Джарвис — автоотправка»", Toast.LENGTH_LONG).show()
            try {
                startActivity(AutoSend.openSettings(this))
            } catch (e: Exception) { }
            return
        }
        val code = Prefs.lastFareCode(this).ifBlank { "45217" }
        FarePilot.start(pkg, code)
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) {
            Toast.makeText(this, "Не смог открыть приложение оплаты", Toast.LENGTH_LONG).show()
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(launch)
            Toast.makeText(
                this,
                "Проба: должен нажать «Оплата» → «Номер» и вписать $code. " +
                    "Потом смотрите «Журнал оплаты»",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Не смог открыть: ${e.message?.take(50)}", Toast.LENGTH_LONG).show()
        }
    }

    /** Что служба видела и что нажимала в Avtobys — для точных правок. */
    private fun showFareLog() {
        AutoLog.attach(this)
        val body = AutoLog.tail(150).lines()
            .filter { it.contains("оплата:") }
            .joinToString("\n")
            .ifBlank { "(пока пусто: команда «оплати проезд» ещё не запускалась)" }
        val pad = (14 * resources.displayMetrics.density).toInt()
        val tv = TextView(this).apply {
            text = "Шаги автозаполнения в Avtobys. Пришлите эти строки, если что-то " +
                "не сработало — по ним видно, какие кнопки служба видела.\n\n" + body
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFDFDFDF.toInt())
            setPadding(pad, pad, pad, pad)
        }
        val sv = android.widget.ScrollView(this).apply {
            addView(tv)
            setPadding(pad, pad / 3, pad, pad / 3)
        }
        val full = "Журнал оплаты Джарвиса (версия ${Updater.localVersion(this)})\n$body"
        android.app.AlertDialog.Builder(this)
            .setTitle("Журнал оплаты")
            .setView(sv)
            .setPositiveButton("Закрыть", null)
            .setNeutralButton("Отправить") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Журнал оплаты Джарвиса")
                    putExtra(Intent.EXTRA_TEXT, full)
                }
                try {
                    startActivity(Intent.createChooser(send, "Отправить журнал"))
                } catch (e: Exception) {
                    val cb = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    try {
                        cb?.setPrimaryClip(android.content.ClipData.newPlainText("журнал", full))
                        Toast.makeText(this, "Скопировал журнал в буфер", Toast.LENGTH_LONG).show()
                    } catch (e2: Exception) {
                        Toast.makeText(this, "Не смог отправить журнал", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    private fun fareStatusText(): String {
        val hands = AutoSend.enabled(this)
        return when {
            hands && Prefs.fareAutofill(this) ->
                "Готово: номер впишу сам, вам останется нажать подтверждение."
            hands ->
                "Спец. возможности включены, но автозаполнение выключено — номер только в буфер."
            else ->
                "Сейчас номер только копируется в буфер. Чтобы Джарвис вписывал его сам, " +
                    "включите «Джарвис — автоотправка» в списке ниже."
        }
    }

    private fun refreshFareStatus() {
        tvFareStatus?.text = fareStatusText()
    }

    // ---------------------------------------------------------- обновления

    /** Проверка обновлений: авто-проверка, кнопка «Проверить сейчас» и ручной APK. */
    private fun addUpdateSection(root: LinearLayout) {
        val upd = Ui.card(this)
        upd.addView(Ui.title(this, "Обновления"))
        upd.addView(Ui.dim(this, "Установлено: ${Updater.localVersion(this)}. " +
            "Обновления берутся из релизов GitHub (${Updater.REPO}); " +
            "скачанный APK передаётся системному установщику — подпись проверяет Android."))
        upd.addView(toggleRow("Проверять обновления при запуске", Prefs.updateAuto(this)) { on ->
            Prefs.setUpdateAuto(this, on)
            if (on) Updater.scheduleChecks(this) else Updater.cancelChecks(this)
        })
        upd.addView(toggleRow("Обновлять сразу, когда вышла новая версия",
            Prefs.updateAutoInstall(this)) { on ->
            Prefs.setUpdateAutoInstall(this, on)
        })
        upd.addView(Ui.dim(this, "Как работает: проверка каждые полчаса, пока приложение " +
            "открыто, и раз в шесть часов в фоне. Новая версия скачивается сама, дальше " +
            "открывается системный установщик — Android требует одно подтверждение " +
            "на любую установку APK, обойти это приложение не может. Если уведомление " +
            "пришло, а приложения нет на экране — нажмите на него, установщик откроется."))
        // свой источник: пригодится, если репозиторий переехал или APK лежит на своём сервере
        val etUrl = EditText(this).apply {
            setText(Prefs.updateUrl(this@SettingsActivity))
            hint = "https://…/version.json (необязательно)"
            setTextColor(getColor(R.color.text_main))
            textSize = 13f
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val saveUrl = Ui.button(this, "Сохранить источник обновлений")
        saveUrl.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        saveUrl.setOnClickListener {
            Prefs.setUpdateUrl(this, etUrl.text.toString())
            Toast.makeText(this, "Источник сохранён", Toast.LENGTH_SHORT).show()
        }
        upd.addView(labelled("Свой источник (URL JSON)", etUrl))
        upd.addView(saveUrl)

        val status = Ui.dim(this, "")
        val check = Ui.button(this, "Проверить сейчас", filled = true)
        check.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        check.setOnClickListener {
            check.isEnabled = false
            status.text = "Проверяю…"
            Thread {
                val result = Updater.check(applicationContext)
                runOnUiThread {
                    check.isEnabled = true
                    when (result) {
                        is Updater.Result.Found -> {
                            status.text = "Доступна версия ${result.release.version}"
                            Updater.showDialog(this, result.release)
                        }
                        Updater.Result.UpToDate -> {
                            val where = Updater.report()
                            status.text =
                                "У вас свежая версия ${Updater.localVersion(this)}" +
                                    if (where.isNotBlank()) "\n$where" else ""
                        }
                        is Updater.Result.Failed -> status.text = result.message
                    }
                }
            }.start()
        }
        upd.addView(check)
        upd.addView(status)

        val page = Ui.button(this, "Страница выпусков")
        page.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        page.setOnClickListener {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/${Updater.REPO}/releases"))
                )
            } catch (e: Exception) {
                Toast.makeText(this, "Нет браузера", Toast.LENGTH_LONG).show()
            }
        }
        upd.addView(page)
        root.addView(upd)
    }

    private fun timeField(value: String): EditText = EditText(this).apply {
        setText(value)
        setTextColor(getColor(R.color.text_main))
        textSize = 15f
        inputType = android.text.InputType.TYPE_CLASS_DATETIME
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun labelled(title: String, field: EditText): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            addView(TextView(this@SettingsActivity).apply {
                text = title
                setTextColor(getColor(R.color.text_dim))
                textSize = 12f
            })
            addView(field)
        }

    private fun toggleRow(title: String, value: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setPadding(0, Ui.dp(this@SettingsActivity, 6), 0, 0)
        }
        row.addView(TextView(this).apply {
            text = title
            setTextColor(getColor(R.color.text_main))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        row.addView(Switch(this).apply {
            isChecked = value
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        })
        return row
    }
}
