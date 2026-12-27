package kz.jarvis.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Фоновая служба голосовой активации.
 *
 * Что делает:
 *  1. непрерывно слушает микрофон и ждёт слово «Джарвис»;
 *  2. услышав его, слушает команду и ВЫПОЛНЯЕТ ЕЁ САМА — приложение
 *     открывать не нужно: ответ озвучивается, поверх экрана появляется сфера;
 *  3. если команда не офлайн-команда — спрашивает Gemini и озвучивает ответ;
 *  4. окно приложения открывается только когда без экрана никак
 *     (звонок, запуск стороннего приложения) и только если Android это
 *     разрешает (нужно разрешение «Показ поверх других окон»).
 *
 * Важное ограничение Android 14+: службу с типом microphone нельзя запустить
 * из фона (в том числе по BOOT_COMPLETED) — только пока приложение видно.
 * Поэтому после перезагрузки приходит уведомление «нажмите, чтобы включить».
 */
class WakeWordService : Service() {

    companion object {
        const val CH_ID = "jarvis_wake"
        const val EXTRA_AUTO_LISTEN = "auto_listen"

        const val ACTION_SPEAK = "kz.jarvis.app.action.SPEAK"
        const val ACTION_RESUME = "kz.jarvis.app.action.RESUME"
        const val ACTION_UI_ACTIVE = "kz.jarvis.app.action.UI_ACTIVE"
        const val ACTION_ENERGY_CHANGED = "kz.jarvis.app.action.ENERGY_CHANGED"
        const val ACTION_OFF = "kz.jarvis.app.action.OFF"
        /** Временно отдать микрофон (запись голосового сообщения). */
        const val ACTION_PAUSE_MIC = "kz.jarvis.app.action.PAUSE_MIC"
        const val ACTION_RESUME_MIC = "kz.jarvis.app.action.RESUME_MIC"

        /** Пауза микрофона: служба отпускает распознаватель на время записи. */
        fun pauseMic(c: Context) {
            try {
                c.startService(Intent(c, WakeWordService::class.java).setAction(ACTION_PAUSE_MIC))
            } catch (e: Exception) { }
        }

        /** Вернуть микрофон службе после записи. */
        fun resumeMic(c: Context) {
            try {
                c.startService(Intent(c, WakeWordService::class.java).setAction(ACTION_RESUME_MIC))
            } catch (e: Exception) { }
        }
        const val EXTRA_TEXT = "kz.jarvis.app.extra.TEXT"

        private const val NOTIF_ID = 1
        // Раньше проверяли каждые 4 секунды и будили CPU даже при исправном
        // микрофоне. RMS-callback теперь отмечает его живым, поэтому 12 секунд достаточно.
        private const val WATCHDOG_MS = 12_000L

        /**
         * Пауза в разговоре, после которой непрерывный диалог заканчивается
         * и Джарвис снова ждёт слово «Джарвис».
         */
        private const val FOLLOW_IDLE_MS = 14_000L

        /** MainActivity на экране — служба в это время молчит, чтобы не мешать. */
        @Volatile
        var uiActive: Boolean = false

        /** Не отправляем повторные start-команды уже живой microphone FGS. */
        @Volatile
        private var serviceAlive = false

        fun start(c: Context) {
            if (serviceAlive) return
            // Android 14+ проверяет while-in-use RECORD_AUDIO уже в момент
            // создания microphone FGS. Не запускаем службу, которую система
            // всё равно запретит перевести в foreground.
            if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                Notify.needRestart(c)
                return
            }
            if (Build.VERSION.SDK_INT >= 34 && !App.uiVisible) {
                Notify.needRestart(c)
                return
            }

            val i = Intent(c, WakeWordService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i)
                else c.startService(i)
            } catch (_: Exception) {
                // Android 12+ запрещает запуск из фона — позовём пользователя уведомлением.
                Notify.needRestart(c)
            }
        }

        fun stop(c: Context) {
            try {
                c.stopService(Intent(c, WakeWordService::class.java))
            } catch (e: Exception) { }
        }

        /** Озвучить фразу службой (например, сработавшее напоминание). */
        fun speak(c: Context, text: String) {
            if (text.isBlank()) return
            // Ради одной TTS-фразы нельзя создавать microphone FGS из фона.
            // Если служба не жива, Speaker умеет озвучить уведомление сам.
            if (!serviceAlive) {
                Speaker.once(c, text)
                return
            }
            try {
                val i = Intent(c, WakeWordService::class.java)
                    .setAction(ACTION_SPEAK)
                    .putExtra(EXTRA_TEXT, text)
                c.startService(i)
            } catch (_: Exception) {
                Speaker.once(c, text)
            }
        }

        /**
         * Сообщить службе, что окно открылось/закрылось. Когда окно открыто,
         * служба сразу освобождает микрофон — им владеет окно, и два
         * распознавателя не конфликтуют (иначе микрофон «сбрасывается»).
         * Выключенную вручную службу не воскрешаем.
         */
        fun notifyUi(c: Context, visible: Boolean) {
            uiActive = visible
            if (!Prefs.wakeOn(c) || !serviceAlive) return
            try {
                c.startService(
                    Intent(c, WakeWordService::class.java)
                        .setAction(if (visible) ACTION_UI_ACTIVE else ACTION_RESUME)
                )
            } catch (_: Exception) { }
        }

        /** Применить новый профиль батареи без перезапуска службы. */
        fun energyChanged(c: Context) {
            // Не создаём microphone FGS только ради перечитывания Prefs: новый
            // экземпляр и так возьмёт профиль при штатном запуске из Activity.
            if (!Prefs.wakeOn(c) || !serviceAlive) return
            try {
                c.startService(
                    Intent(c, WakeWordService::class.java).setAction(ACTION_ENERGY_CHANGED)
                )
            } catch (_: Exception) { }
        }
    }

    private enum class Mode { WAKE, COMMAND }

    /** Фразы, после которых разговор завершается (ждём «Джарвис» снова). */
    private val GOODBYE = Regex(
        "^(пока|до свидания|прощай|отбой|до встречи|вс[её] пока|на сегодня вс[её]|" +
            "заверши разговор|заканчиваем|хватит на сегодня|спасибо пока|пока джарвис)$"
    )

    private val ui = Handler(Looper.getMainLooper())
    private var speech: SpeechRecognizer? = null
    private var tone: ToneGenerator? = null
    private var tts: TtsController? = null
    private var overlay: OverlayController? = null
    private var powerManager: PowerManager? = null
    private var powerReceiverRegistered = false
    private var charging = false
    private var energyMode = Energy.Mode.DEFAULT
    private var lastNotificationState = ""
    private var foregroundStarted = false

    private var running = false
    private var mode = Mode.WAKE
    @Volatile private var speaking = false

    /** Идёт долгая работа (поиск в интернете, Клод, сборка презентации). */
    @Volatile private var working = false
    private var lastTrigger = 0L
    /** Когда Джарвиса звали последний раз (переживает перезапуск службы). */
    private var lastWake = 0L
    /** Уже слышали «Джарвис» в частичных результатах текущей сессии. */
    private var partialWake = false
    /** Сколько частичных результатов подряд содержит слово-триггер. */
    private var partialHits = 0
    private var lastCallback = SystemClock.elapsedRealtime()
    private var snoozeUntil = 0L
    private var errorStreak = 0

    /**
     * Непрерывный диалог: после ответа Джарвис продолжает слушать следующую
     * реплику без нового «Джарвис» и закрывает сессию после тишины.
     */
    @Volatile private var followUp = false

    /** В непрерывном диалоге сейчас пауза — ждём следующую реплику. */
    @Volatile private var waitingFollowUp = false

    /** До какого момента ждём следующую реплику (иначе сессия закрывается). */
    private var followDeadline = 0L

    /** После ответа сессию нужно закрыть (запуск окна/приложения, «пока»…). */
    private var closeAfterReply = false

    /** Поколение перезапусков: новый restartListening отменяет старые отложенные. */
    private var listenGen = 0

    /** Сколько раз подряд распознаватель умер молча (без колбэков). */
    private var silentDrops = 0

    /** Показали ли уведомление «микрофон сбрасывался» (чтобы вернуть «в строю»). */
    private var noticedMicDrop = false

    /** Показали ли «микрофон выключен в системе». */
    private var noticedMicMute = false

    /** Микрофон временно отдан другому действию (запись голосового). */
    @Volatile private var micPaused = false

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------ жизненный цикл

    override fun onCreate() {
        super.onCreate()
        // Первая операция службы после обязательного super: Android 16/Vivo
        // даёт считаные секунды после startForegroundService и больше не
        // прощает даже короткую инициализацию до startForeground().
        if (promoteToForeground()) serviceAlive = true else stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Обязательно до разбора action, SharedPreferences, TTS и любых других
        // действий. Повторный вызов безопасен и ничего не пересоздаёт.
        if (!promoteToForeground()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        serviceAlive = true

        when (intent?.action) {
            ACTION_OFF -> {
                Prefs.setWakeOn(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_MIC -> {
                micPaused = true
                followUp = false
                waitingFollowUp = false
                listenGen++
                try { speech?.destroy() } catch (e: Exception) { }
                speech = null
                notifyState("Микрофон передан записи голосового…")
            }
            ACTION_RESUME_MIC -> {
                micPaused = false
                if (running) restartListening(400)
            }
            ACTION_SPEAK -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                if (running && text.isNotBlank()) say(text)
                else if (text.isNotBlank()) Speaker.once(this, text)
                if (!running) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
            }
            ACTION_RESUME -> {
                if (running && !snoozed() && speech == null) restartListening(200)
            }
            ACTION_ENERGY_CHANGED -> {
                energyMode = Prefs.energyMode(this)
            lastWake = Prefs.lastWakeAt(this)
            }
            ACTION_UI_ACTIVE -> {
                // окно приложения открылось — отдаём ему микрофон немедленно,
                // иначе два распознавателя дерутся и микрофон «сбрасывается».
                // Заодно закрываем непрерывный диалог: дальше говорит окно.
                if (running) {
                    followUp = false
                    waitingFollowUp = false
                    mode = Mode.WAKE
                    try { speech?.destroy() } catch (e: Exception) { }
                    speech = null
                    // Не опрашиваем состояние каждые три секунды: при закрытии
                    // окна MainActivity пришлёт ACTION_RESUME, а watchdog остаётся
                    // резервной страховкой.
                    listenGen++
                }
            }
        }

        if (!running) {
            running = true
            mode = Mode.WAKE
            followUp = false
            waitingFollowUp = false
            closeAfterReply = false
            snoozeUntil = Prefs.snoozeUntil(this)
            energyMode = Prefs.energyMode(this)
            registerPowerState()
            AudioFx.sync(this)   // шумоподавление микрофона
            Voice.syncFx(this)   // эффект «брони» для голоса, если включён
            tone = try {
                ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
            } catch (e: Exception) { null }
            tts = TtsController(this, { })
            tts?.enabled = Prefs.ttsOn(this)
            overlay = OverlayController(this)
            ui.postDelayed({ restartListening() }, 250)
            ui.postDelayed(watchdog, WATCHDOG_MS)
        }
        // Android 14+ не имеет права восстановить microphone FGS, пока
        // приложение не видно. START_STICKY там создавал запрещённый фоновый
        // рестарт и новый таймаут; пользователь поднимет службу из уведомления.
        return if (Build.VERSION.SDK_INT >= 34) START_NOT_STICKY else START_STICKY
    }

    override fun onDestroy() {
        serviceAlive = false
        running = false
        foregroundStarted = false
        ui.removeCallbacks(watchdog)
        try { speech?.destroy() } catch (e: Exception) { }
        speech = null
        try { tone?.release() } catch (e: Exception) { }
        tone = null
        tts?.shutdown()
        tts = null
        overlay?.hide()
        if (powerReceiverRegistered) {
            try { unregisterReceiver(powerReceiver) } catch (_: Exception) { }
            powerReceiverRegistered = false
        }
        powerManager = null
        Voice.releaseFx()
        // служба умерла и окно закрыто — шумоподавление больше не нужно
        if (!App.uiVisible) AudioFx.release()
        super.onDestroy()
    }

    /** Один системный receiver вместо опроса батареи после каждой сессии. */
    private fun registerPowerState() {
        powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerReceiverRegistered) return
        try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val sticky = if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(powerReceiver, filter)
            }
            powerReceiverRegistered = true
            if (sticky != null) powerReceiver.onReceive(this, sticky)
        } catch (_: Exception) { }
    }

    private fun wakeIdleDelay(): Long {
        val pm = powerManager
        val interactive = isInteractive()
        val powerSave = try { pm?.isPowerSaveMode ?: false } catch (_: Exception) { false }
        val idle = isDeviceIdle()
        return Energy.wakeRestartDelayMs(
            energyMode, interactive, charging, powerSave, idle, batteryLevel(),
            sensitivity(), recentWake()
        )
    }

    private fun sensitivity(): Energy.Sensitivity =
        try { Prefs.wakeSensitivity(this) } catch (e: Exception) { Energy.Sensitivity.BALANCED }

    /**
     * Недавно Джарвиса уже звали — значит человек рядом и, скорее всего,
     * позовёт снова. В это время микрофон почти не закрываем: именно на паузах
     * между сессиями и терялось «Джарвис», сказанное издалека.
     */
    private fun recentWake(): Boolean {
        val last = lastWake
        return last > 0 && System.currentTimeMillis() - last < Energy.RECENT_WAKE_MS
    }

    private fun isInteractive(): Boolean = try {
        powerManager?.isInteractive ?: true
    } catch (e: Exception) {
        true
    }

    /** Телефон в Doze: микрофон и сеть система всё равно душит. */
    private fun isDeviceIdle(): Boolean = try {
        if (Build.VERSION.SDK_INT >= 23) powerManager?.isDeviceIdleMode ?: false else false
    } catch (e: Exception) {
        false
    }

    private fun batteryLevel(): Int = try {
        (getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    } catch (e: Exception) {
        100
    }

    /**
     * Немедленно выполняет контракт startForegroundService. На API 29+ тип
     * передаём явно; на Android 14+ для него одновременно нужны manifest-
     * permission FOREGROUND_SERVICE_MICROPHONE, RECORD_AUDIO и видимое окно.
     */
    private fun promoteToForeground(): Boolean {
        if (foregroundStarted) return true
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Notify.needRestart(this)
            return false
        }
        // Microphone — while-in-use type. Android 14–16 бросает SecurityException,
        // если новый экземпляр службы создаётся, когда приложение уже в фоне.
        if (Build.VERSION.SDK_INT >= 34 && !App.uiVisible) {
            Notify.needRestart(this)
            return false
        }

        return try {
            val state = "Слушаю слово «Джарвис»…"
            val n = notification(state)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIF_ID,
                    n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, n)
            }
            foregroundStarted = true
            lastNotificationState = state
            true
        } catch (_: Exception) {
            // Останавливаемся сразу: тогда система снимает ожидающий контракт
            // startForegroundService вместо ForegroundServiceDidNotStartInTime.
            Notify.needRestart(this)
            false
        }
    }

    // ------------------------------------------------------------ уведомления

    private fun notification(state: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val off = PendingIntent.getService(
            this, 3,
            Intent(this, WakeWordService::class.java).setAction(ACTION_OFF),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CH_ID) else Notification.Builder(this)
        return b
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Джарвис на связи")
            .setContentText(state)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Выключить", off)
            .build()
    }

    private fun notifyState(state: String) {
        // NotificationManager — межпроцессный вызов. Не пересобираем одно и то
        // же уведомление при каждом callback распознавателя.
        if (state == lastNotificationState) return
        lastNotificationState = state
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(state))
        } catch (e: Exception) { }
    }

    // ------------------------------------------------------------ слушание

    private fun snoozed(): Boolean {
        if (snoozeUntil > System.currentTimeMillis()) return true
        val fromPrefs = Prefs.snoozeUntil(this)   // «спи N минут» могли сказать в окне приложения
        if (fromPrefs > System.currentTimeMillis()) {
            snoozeUntil = fromPrefs
            return true
        }
        snoozeUntil = 0
        return false
    }

    private fun recognizerIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            val sn = sensitivity()
            val fast = sn != Energy.Sensitivity.ECONOMY
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            // В ожидании частичные результаты нужны для быстрого отклика:
            // «Джарвис» видно ещё до конца фразы. В экономичном профиле их не
            // просим — это десятки IPC-callback в секунду.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, mode != Mode.WAKE || fast)
            // Больше гипотез — больше шансов, что «Джарвис» окажется хотя бы в
            // одной: вдалеке распознаватель часто теряет слово в первом варианте.
            putExtra(
                RecognizerIntent.EXTRA_MAX_RESULTS,
                if (mode == Mode.WAKE) (if (fast) 3 else 2) else 3
            )
            // Офлайн-модель экономит радиомодуль, но слышит хуже. Включаем её
            // только когда пользователь сам выбрал экономию заряда.
            if (mode == Mode.WAKE && !fast) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // Длинные команды (например, сообщение в WhatsApp) должны
            // распознаваться целиком, а не обрываться после двух слов.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1900L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }

    /**
     * Единственный способ (пере)запустить распознавание.
     *
     * Вызовы «гоняются по поколениям»: каждый новый вызов отменяет все прежние
     * отложенные перезапуски, поэтому копии распознавателя не плодятся и
     * микрофон не дёргается попусту (раньше отложенные циклы накапливались —
     * после закрытия окна приложения залпом создавались десятки распознавателей
     * и микрофон «сбрасывался»).
     */
    private fun restartListening(delay: Long = 300, recreate: Boolean = false) {
        if (!running || micPaused) return
        val gen = ++listenGen
        ui.postDelayed({
            if (!running || gen != listenGen) return@postDelayed
            // говорит ли кто-то из Джарвисов (окно, служба, напоминание) —
            // микрофон в это время не включаем: услышим собственный голос.
            // Флаг recreate несём дальше: watchdog действительно должен
            // заменить зависший экземпляр после окончания речи/сна.
            if (speaking || SpeechState.speaking()) {
                restartListening(500, recreate)
                return@postDelayed
            }
            if (snoozed()) {
                // snooze() уже поставил один таймер на точное время пробуждения;
                // если сон пришёл из окна, watchdog проверит окончание. Не
                // будим CPU каждые пять секунд на протяжении всего сна.
                return@postDelayed
            }
            if (uiActive && mode == Mode.WAKE) {
                // окно приложения открыто и само владеет микрофоном — не мешаем,
                // но если микрофон остался у нас, освобождаем
                try { speech?.destroy() } catch (_: Exception) { }
                speech = null
                // ACTION_RESUME поднимет микрофон, когда окно закроется.
                // Циклическая проверка каждые 3 секунды здесь только будила CPU.
                return@postDelayed
            }
            if (recreate) {
                try { speech?.destroy() } catch (_: Exception) { }
                speech = null
            }
            if (speech == null && !SpeechRecognizer.isRecognitionAvailable(this)) {
                notifyState("Распознавание речи недоступно на этом устройстве")
                restartListening(60_000, recreate = true)
                return@postDelayed
            }
            try {
                // Один SpeechRecognizer можно штатно использовать для многих
                // последовательных сессий. Раньше мы destroy/create делали
                // после каждой тишины — это заново связывало speech service и
                // аудиотракт десятки раз в час.
                if (speech == null) {
                    speech = SpeechRecognizer.createSpeechRecognizer(this).apply {
                        setRecognitionListener(listener)
                    }
                }
                speech?.startListening(recognizerIntent())
                lastCallback = SystemClock.elapsedRealtime()
            } catch (_: Exception) {
                try { speech?.destroy() } catch (_: Exception) { }
                speech = null
                restartListening(2_000, recreate = true)
            }
        }, delay)
    }

    /**
     * Страховка от «залипшего» распознавателя: иногда он умирает молча (сервис
     * Google обновился, микрофон перехватило другое приложение, аудиотракт
     * перезапустился) — колбэков нет, ошибок нет. Тогда поднимаем заново,
     * с нарастающей паузой, чтобы не долбить систему.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            if (snoozed()) {
                // Во сне нет смысла будить watchdog каждые 12 секунд.
                val remaining = (snoozeUntil - System.currentTimeMillis())
                    .coerceAtLeast(WATCHDOG_MS)
                ui.postDelayed(this, remaining)
                return
            }
            ui.postDelayed(
                this, Energy.watchdogMs(energyMode, isInteractive(), charging, sensitivity())
            )
            if (micPaused) {
                ui.postDelayed(this, WATCHDOG_MS)
                return
            }
            if (speaking || working || SpeechState.speaking()) return
            val idle = SystemClock.elapsedRealtime() - lastCallback
            when {
                mode == Mode.WAKE && uiActive -> { /* микрофон у окна приложения */ }
                mode == Mode.WAKE && idle > 35_000 -> {
                    silentDrops++
                    val delay = when {
                        silentDrops <= 2 -> 0L
                        silentDrops <= 5 -> 5_000L
                        else -> 30_000L
                    }
                    if (silentDrops >= 2) {
                        noticedMicDrop = true
                        notifyState("Микрофон сбрасывался — перезапускаю прослушивание…")
                    }
                    restartListening(delay, recreate = true)
                }
                // непрерывный диалог: собеседник замолчал — сессия закрыта,
                // снова ждём «Джарвис»
                mode == Mode.COMMAND && followUp && waitingFollowUp &&
                    !speaking && !working &&
                    System.currentTimeMillis() > followDeadline -> {
                    endFollowUpSession()
                }
                mode == Mode.COMMAND && !waitingFollowUp && idle > 18_000 -> {
                    say("Не расслышал, сэр.") { backToWake() }
                }
            }
            // микрофон выключили системным тумблером? Скажем об этом один раз
            try {
                val am = getSystemService(AudioManager::class.java) ?: return
                if (am.isMicrophoneMute) {
                    if (!noticedMicMute) {
                        noticedMicMute = true
                        notifyState("Микрофон выключен в системе — включите его, сэр")
                    }
                } else {
                    noticedMicMute = false
                }
            } catch (e: Exception) { }
        }
    }

    // ------------------------------------------------------------ пробуждение

    /**
     * Услышали «Джарвис». Если следом в той же фразе уже была команда
     * ([tail]) — выполняем её сразу; иначе слушаем команду.
     *
     * Почему без «Слушаю, сэр.» в непрерывном диалоге: пока Джарвис говорит
     * эту фразу, микрофон закрыт (иначе услышим собственный голос) — и команду
     * приходится ждать 2–3 секунды. Теперь после сигнала микрофон свободен
     * почти сразу, а сферу с текстом «Слушаю, сэр…» видно поверх экрана.
     */
    private fun onWake(tail: String? = null, beepNow: Boolean = true): Boolean {
        // Джарвис сам сейчас говорит (доклад о презентации, напоминание,
        // ответ из окна приложения) — микрофон поймал его собственный голос,
        // а не человека. Это не пробуждение.
        if (SpeechState.speaking()) return true
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 3_500) return true // недавно срабатывали — молчим
        lastTrigger = now
        lastWake = now
        try { Prefs.setLastWakeAt(this, now) } catch (e: Exception) { }
        if (beepNow) beep()

        val phrase = tail?.trim().orEmpty()

        // «Джарвис, включи фонарик» одной фразой — команда уже есть, окно не нужно
        if (phrase.isEmpty() && App.uiVisible) {
            // приложение открыто и команды в фразе нет — микрофон отдаём окну
            launchActivity(listen = true)
            restartListening(6_000)
            return true
        }

        mode = Mode.COMMAND
        followUp = Prefs.followUp(this)
        waitingFollowUp = false
        closeAfterReply = false
        notifyState("Слушаю команду…")
        overlay?.show("Слушаю, сэр…")

        if (phrase.isNotEmpty()) {
            // «Джарвис, который час» — вся фраза уже в микрофоне, не переслушиваем
            overlay?.show("«$phrase»")
            handleCommand(phrase)
            return true
        }
        if (followUp) {
            // непрерывный диалог: микрофон почти сразу, «Слушаю, сэр» не говорим
            restartListening(120)
        } else {
            // старый режим: короткое подтверждение и слушаем
            say("Слушаю, сэр.") {
                ui.postDelayed({
                    mode = Mode.COMMAND
                    restartListening(0)
                }, 150)
            }
        }
        return true
    }

    private fun beep() {
        try { tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 150) } catch (e: Exception) { }
        try {
            val v = if (Build.VERSION.SDK_INT >= 31) getSystemService(Vibrator::class.java)
            else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as Vibrator?
            v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 60, 70, 60), -1))
        } catch (e: Exception) { }
    }

    private fun backToWake(recreate: Boolean = false) {
        followUp = false
        waitingFollowUp = false
        mode = Mode.WAKE
        overlay?.autoHide(2_500)
        notifyState("Слушаю слово «Джарвис»…")
        restartListening(350, recreate)
    }

    /** Тихая концовка непрерывного диалога: собеседник замолчал. */
    private fun endFollowUpSession() {
        if (!running) return
        followUp = false
        waitingFollowUp = false
        overlay?.update("Жду «Джарвис»…")
        overlay?.autoHide(1_500)
        notifyState("Слушаю слово «Джарвис»…")
        mode = Mode.WAKE
        restartListening(350)
    }

    /**
     * Что делать после произнесённого ответа: в непрерывном диалоге — снова
     * слушать следующую реплику (без «Джарвис»), иначе — вернуться к ожиданию
     * слова.
     */
    private fun afterReply() {
        if (!running) return
        if (followUp && mode == Mode.COMMAND && !closeAfterReply && !snoozed()) {
            waitingFollowUp = true
            followDeadline = System.currentTimeMillis() + FOLLOW_IDLE_MS
            overlay?.update("Слушаю, сэр… (можно без «Джарвис»)")
            restartListening(500)
            return
        }
        backToWake()
    }

    // ------------------------------------------------------------ выполнение команды

    private fun handleCommand(raw: String) {
        val text = raw.trim()
        if (text.isBlank()) {
            backToWake()
            return
        }
        waitingFollowUp = false
        closeAfterReply = false

        val norm = CommandEngine.normalize(text)
        // одно «Джарвис» посреди разговора — команды нет, просто слушаем дальше
        if (norm.isEmpty()) {
            if (followUp) {
                waitingFollowUp = true
                followDeadline = System.currentTimeMillis() + FOLLOW_IDLE_MS
                restartListening(250)
            } else {
                backToWake()
            }
            return
        }
        // в непрерывном диалоге «пока» / «отбой» завершают разговор
        if (followUp && GOODBYE.matches(norm)) closeAfterReply = true

        overlay?.update("«$text»")
        notifyState("Думаю…")

        val outcome = try {
            CommandEngine.execute(this, text)
        } catch (e: Exception) {
            null
        }

            if (outcome != null) {
            Conversation.add(text, true)
            if (outcome.reply.isNotBlank()) Conversation.add(outcome.reply, false)

            // уходим в сон / открываем окно / чужое приложение —
            // непрерывный диалог на этом заканчивается
            if (outcome.sleepMinutes > 0) {
                closeAfterReply = true
                snooze(outcome.sleepMinutes)
            }
            if (outcome.launch != null) {
                closeAfterReply = true
                launch(outcome.launch)
            }
            if (outcome.openApp) {
                closeAfterReply = true
                launchActivity(false)
            }
            if (outcome.endDialog) {
                closeAfterReply = true
            }

            if (outcome.stopWake) {
                Prefs.setWakeOn(this, false)
                say(outcome.reply) { stopSelf() }
                return
            }
            if (outcome.async != null) {
                // сначала голосом подтверждаем, что взялись за дело
                if (outcome.reply.isNotBlank()) say(outcome.reply)
                working = true
                notifyState("Работаю над запросом…")
                Thread {
                    var answer = "Не получилось, сэр."
                    try {
                        outcome.async(this) { answer = it }
                    } catch (e: Throwable) {
                        // ловим всё, включая Error: фоновый поток не должен
                        // уронить процесс — иначе приложение вылетит прямо
                        // посреди озвучки приветствия
                        answer = "Ошибка: ${e.message?.take(80) ?: "неизвестно"}"
                    }
                    ui.post {
                        working = false
                        say(answer) { afterReply() }
                    }
                }.start()
                return
            }
            // «стоп»/«хватит» (silent) тоже продолжают слушать — собеседник
            // прервал ответ и хочет сказать следующее
            say(if (outcome.silent) "" else outcome.reply, outcome.mood) { afterReply() }
            return
        }

        // не офлайн-команда — спрашиваем ИИ
        if (!Llm.ready(this)) {
            // откроем окно с настройками ключа — диалог службы завершаем
            closeAfterReply = true
            say("Такой команды офлайн у меня нет, сэр. " + Llm.missingKeyText(this)) {
                launchActivity(false)
                afterReply()
            }
            return
        }
        Conversation.add(text, true)
        working = true
        Llm.chatAsync(this, Conversation.history(), text) { answer ->
            val final = try {
                Research.afterModel(this, text, answer)
            } catch (_: Throwable) {
                answer
            }
            ui.post {
                working = false
                Conversation.add(final, false)
                say(final) { afterReply() }
            }
        }
    }

    private fun snooze(minutes: Int) {
        snoozeUntil = System.currentTimeMillis() + minutes * 60_000L
        Prefs.setSnoozeUntil(this, snoozeUntil)
        try { speech?.destroy() } catch (e: Exception) { }
        speech = null
        overlay?.hide()
        val until = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(snoozeUntil))
        notifyState("Сплю до $until")
        ui.postDelayed({
            snoozeUntil = 0
            Prefs.setSnoozeUntil(this, 0)
            if (running) {
                notifyState("Слушаю слово «Джарвис»…")
                restartListening(0)
            }
        }, minutes * 60_000L)
    }

    // ------------------------------------------------------------ речь / окна

    /**
     * @param mood интонация из команды «скажи радостно: …»; null — настроение
     *             определяется по самому тексту ответа ([Emotion])
     */
    private fun say(
        text: String,
        mood: Emotion.Mood? = null,
        attempt: Int = 0,
        onDone: () -> Unit = {}
    ) {
        if (text.isBlank() || !Prefs.ttsOn(this)) {
            onDone()
            return
        }
        val t = tts
        tts?.enabled = Prefs.ttsOn(this)
        if (t == null || !t.ready) {
            if (attempt < 6) ui.postDelayed({ say(text, mood, attempt + 1, onDone) }, 400) else onDone()
            return
        }
        speaking = true
        overlay?.update(text)
        t.speak(text, mood) {
            speaking = false
            ui.postDelayed({ onDone() }, 200)
        }
    }

    private fun launch(i: Intent) {
        try {
            if (i.flags and Intent.FLAG_ACTIVITY_NEW_TASK == 0) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(i)
            lastTrigger = System.currentTimeMillis()
        } catch (e: Exception) {
            // Android 10+ не пускает Activity из фона без «поверх других окон»
            val msg = "Не смог открыть окно из фона — включите «Показ поверх других окон» в настройках Джарвиса."
            overlay?.update(msg)
            notifyState(msg)
        }
    }

    private fun launchActivity(listen: Boolean) {
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (listen) i.putExtra(EXTRA_AUTO_LISTEN, true)
        try {
            startActivity(i)
        } catch (e: Exception) {
            overlay?.update("Откройте Джарвис вручную, сэр — Android не дал поднять окно из фона.")
        }
    }

    // ------------------------------------------------------------ распознаватель

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            lastCallback = SystemClock.elapsedRealtime()
            silentDrops = 0
            errorStreak = 0
            // новая сессия — счётчики частичных результатов начинаются заново
            partialWake = false
            partialHits = 0
            if (noticedMicDrop) {
                // микрофон сбрасывался, но мы его вернули — сообщаем
                noticedMicDrop = false
                notifyState("Микрофон снова в строю — слушаю слово «Джарвис»")
            }
        }

        override fun onBeginningOfSpeech() {
            lastCallback = SystemClock.elapsedRealtime()
        }

        override fun onRmsChanged(rmsdB: Float) {
            // RMS — признак, что распознаватель жив. Раньше watchdog этого не
            // знал и каждые ~15 секунд уничтожал исправный микрофон, создавая
            // новый SpeechRecognizer и лишнюю нагрузку.
            val now = SystemClock.elapsedRealtime()
            if (now - lastCallback >= 2_000L) lastCallback = now
        }

        override fun onBufferReceived(buffer: ByteArray?) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastCallback >= 2_000L) lastCallback = now
        }

        override fun onEndOfSpeech() {
            lastCallback = SystemClock.elapsedRealtime()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            lastCallback = SystemClock.elapsedRealtime()
            val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (mode != Mode.WAKE) {
                val t = list?.firstOrNull()
                if (!t.isNullOrBlank()) overlay?.update("«$t»")
                return
            }
            if (SpeechState.speaking()) return
            // Частичные результаты приходят ещё до конца фразы. Раньше мы их
            // игнорировали и ждали onResults — то есть 1–2 секунды тишины,
            // прежде чем Джарвис вообще отреагирует. Теперь слово находится
            // раньше, но распознавание НЕ обрываем: команда из той же фразы
            // («Джарвис, включи фонарик») продолжает писаться и приходит в
            // onResults целиком.
            val hit = list?.any { !it.isNullOrBlank() && WakeWords.contains(it) } == true
            if (!hit) {
                partialHits = 0
                return
            }
            // Подтверждаем двумя частичными результатами подряд: одиночная
            // случайная гипотеза не должна будить Джарвиса.
            partialHits++
            if (partialHits < 2 || partialWake) return
            partialWake = true
            lastWake = System.currentTimeMillis()
            try { Prefs.setLastWakeAt(this@WakeWordService, lastWake) } catch (e: Exception) { }
            // Это и есть быстрый отклик: сигнал и вибрация сразу, как только
            // услышали имя, не дожидаясь, пока человек договорит.
            beep()
            overlay?.show("Слушаю, сэр…")
            notifyState("Слышу вас, сэр…")
        }

        override fun onResults(results: Bundle?) {
            lastCallback = SystemClock.elapsedRealtime()
            errorStreak = 0
            silentDrops = 0
            val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (mode == Mode.WAKE) {
                var hit = false
                var bestTail = ""
                // «Джарвис» уже был слышен в частичных результатах: даже если
                // финальная гипотеза его потеряла, человека мы услышали.
                val fromPartial = partialWake
                partialWake = false
                partialHits = 0
                if (!SpeechState.speaking() && texts != null) {
                    // распознаватель даёт несколько гипотез: берём ту, где после
                    // «Джарвис» осталось больше слов — команда не теряется
                    for (t in texts) {
                        if (t.isNullOrBlank()) continue
                        val (isWake, tail) = WakeWords.split(t)
                        if (!isWake) continue
                        hit = true
                        if (tail.length > bestTail.length) bestTail = tail
                    }
                }
                if (hit || fromPartial) {
                    if (!hit && fromPartial) {
                        // финальная гипотеза потеряла имя — берём самый длинный
                        // текст как команду, иначе слушаем её отдельно
                        val tail = texts?.filter { !it.isNullOrBlank() }
                            ?.maxByOrNull { it.length }
                            ?.let { WakeWords.trimWake(it) }
                            .orEmpty()
                        bestTail = tail
                    }
                    onWake(bestTail.ifBlank { null }, beepNow = !fromPartial)
                } else {
                    restartListening(wakeIdleDelay())
                }
            } else {
                val text = texts?.firstOrNull { !it.isNullOrBlank() }
                if (text.isNullOrBlank()) {
                    if (waitingFollowUp) {
                        // непрерывный диалог: тишина — просто слушаем дальше
                        restartListening(300)
                    } else {
                        say("Не расслышал, сэр.") { backToWake() }
                    }
                } else {
                    try { speech?.stopListening() } catch (e: Exception) { }
                    handleCommand(text)
                }
            }
        }

        override fun onError(error: Int) {
            lastCallback = SystemClock.elapsedRealtime()
            if (mode == Mode.COMMAND &&
                (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            ) {
                if (waitingFollowUp) {
                    // пауза в непрерывном диалоге: не нудим «не расслышал»,
                    // а тихо ждём следующую реплику (сессию закроет watchdog)
                    restartListening(250)
                } else {
                    say("Не расслышал, сэр.") { backToWake() }
                }
                return
            }
            if (mode == Mode.WAKE &&
                (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            ) {
                // Обычная тишина — не ошибка. Но если «Джарвис» уже прозвучал в
                // частичных результатах, это не тишина, а вызов: отвечаем.
                val heard = partialWake
                partialWake = false
                partialHits = 0
                errorStreak = 0
                silentDrops = 0
                if (heard && !SpeechState.speaking()) {
                    onWake(null, beepNow = false)
                } else {
                    restartListening(wakeIdleDelay())
                }
                return
            }
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                notifyState("Нет доступа к микрофону — откройте Джарвис и дайте разрешение")
                Notify.needRestart(this@WakeWordService)
                restartListening(30_000, recreate = true)
                return
            }
            errorStreak++
            // микрофон перехватило другое приложение или аудиотракт перезапустился
            val micTrouble = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_AUDIO ||
                    error == SpeechRecognizer.ERROR_CLIENT
            if (micTrouble && errorStreak >= 2) {
                noticedMicDrop = true
                notifyState(
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
                        "Микрофон занят другим приложением — пробую вернуть…"
                    else
                        "Микрофон сбрасывался — переподключаюсь…"
                )
            }
            val delay = when {
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 900L
                error == SpeechRecognizer.ERROR_AUDIO -> 2_500L
                errorStreak > 6 -> { errorStreak = 0; 15_000L }
                else -> 500L
            }
            if (mode == Mode.COMMAND && errorStreak > 2 && !waitingFollowUp) {
                backToWake(recreate = true)
            } else {
                // Неожиданная ошибка могла оставить binder/аудиотракт в
                // плохом состоянии; здесь экономия на reuse неуместна.
                restartListening(delay, recreate = true)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
