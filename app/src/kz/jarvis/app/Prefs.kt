package kz.jarvis.app

import android.content.Context

object Prefs {
    private const val NAME = "jarvis"
    private const val K_API = "api_key"           // легаси: ключ Gemini из версии 2.0
    private const val K_PROVIDER = "provider"
    private const val K_TTS = "tts_on"
    private const val K_WAKE = "wake_on"
    private const val K_NOISE = "noise_suppressor"
    private const val K_ENERGY = "energy_mode"
    private const val K_SENSITIVITY = "wake_sensitivity"
    private const val K_LAST_WAKE = "last_wake_at"
    private const val K_HELLO = "said_hello"
    private const val K_SNOOZE = "snooze_until"
    private const val K_BOOT_HINT = "boot_hint_shown"

    // непрерывный диалог
    private const val K_FOLLOW = "follow_up"

    // восстановление интернета через публичный Wi‑Fi без пароля
    private const val K_OPEN_WIFI = "open_wifi_auto"
    private const val K_OPEN_WIFI_STATUS = "open_wifi_status"
    private const val K_OPEN_WIFI_SUGGESTIONS = "open_wifi_suggestions"
    private const val K_OPEN_WIFI_LEGACY = "open_wifi_legacy_networks"

    // звонки: всегда выбирать первую SIM, когда их две
    private const val K_CALL_SIM = "call_sim_first"

    // автоответчик в мессенджерах
    private const val K_AUTO = "auto_reply"
    private const val K_AUTO_SCREEN = "auto_reply_screen_off"
    private const val K_AUTO_LOC = "auto_reply_location"
    private const val K_AUTO_VOICE = "auto_reply_voice"
    private const val K_AUTO_RULES = "auto_reply_rules"
    private const val K_AUTO_HINT_DAY = "auto_reply_hint_day"

    // голос
    private const val K_VOICE = "voice_profile"
    private const val K_PITCH = "voice_pitch"
    private const val K_RATE = "voice_rate"
    private const val K_VOICE_NAME = "voice_name"
    private const val K_VOICE_FX = "voice_fx"
    private const val K_EXPRESSION = "voice_expression"

    // исследования и презентации
    private const val K_CLAUDE_APP = "claude_app"
    private const val K_DECK_URI = "deck_uri"
    private const val K_DECK_PATH = "deck_path"
    private const val K_DECK_TOPIC = "deck_topic"

    // изучение темы и наблюдение за экраном
    private const val K_STUDY_TOPIC = "study_pending_topic"
    private const val K_SCREEN_WATCH = "screen_watch"

    // ежедневный доклад (секретарь)
    private const val K_BRIEF_MORNING = "brief_morning"
    private const val K_BRIEF_MORNING_TIME = "brief_morning_time"
    private const val K_BRIEF_EVENING = "brief_evening"
    private const val K_BRIEF_EVENING_TIME = "brief_evening_time"
    private const val K_BRIEF_CALENDAR = "brief_calendar"
    private const val K_BRIEF_REMINDERS = "brief_reminders"
    private const val K_BRIEF_NOTES = "brief_notes"
    private const val K_BRIEF_WEATHER = "brief_weather"
    private const val K_BRIEF_VOICE = "brief_voice"
    private const val K_QUIET_ON = "quiet_on"
    private const val K_QUIET_FROM = "quiet_from"
    private const val K_QUIET_TO = "quiet_to"
    private const val K_CALENDAR_ID = "calendar_id"
    private const val K_BRIEF_LAST = "brief_last"
    private const val K_BRIEF_NOTIF = "brief_notifications"
    private const val K_ARMED_EVENTS = "armed_events"

    // звонки
    private const val K_CALL_SHOW_TARGET = "call_show_target"
    private const val K_CALL_REPORT = "call_report"

    // анализ экрана
    private const val K_SCREEN_SEND = "screen_send_image"
    private const val K_SCREEN_LAST_MODE = "screen_last_mode"
    private const val K_CAMERA_LOOK = "camera_look"
    private const val K_NET_FULL = "net_full_control"
    private const val K_NET_GLOBAL = "net_global"
    private const val K_FARE_AUTOFILL = "fare_autofill"

    /** Объявлять входящие звонки WhatsApp (по умолчанию включено). */
    private const val K_CALL_ANNOUNCE = "call_announce"

    /** Отметка «очередь сети переслана до этого времени». */
    private const val K_NET_QUEUE_FROM = "net_queue_from"

    /** Проброс порта на роутере (UPnP): включён, время попытки, ответ. */
    private const val K_NET_UPNP = "net_upnp"
    private const val K_NET_TUNNEL = "net_tunnel"
    private const val K_NET_UPNP_AT = "net_upnp_at"
    private const val K_NET_UPNP_STATUS = "net_upnp_status"
    private const val K_FARE_APP = "fare_app"
    private const val K_FARE_CODE = "fare_code"
    private const val K_FARE_ROUTE = "fare_route"

    // сеть Джарвисов
    private const val K_NET_ENABLED = "net_enabled"
    private const val K_NET_NAME = "net_device_name"
    private const val K_NET_SHARE = "net_share_status"
    private const val K_NET_ACTIONS = "net_allow_actions"
    private const val K_UPDATE_AUTO = "update_auto"
    private const val K_UPDATE_INSTALL = "update_auto_install"
    private const val K_UPDATE_LAST = "update_last_check"
    private const val K_UPDATE_SKIP = "update_skip_version"
    private const val K_UPDATE_URL = "update_url"
    private const val K_NET_PORT = "net_port"

    // секундомер
    private const val K_SW_RUN = "sw_run"
    private const val K_SW_START = "sw_start"
    private const val K_SW_ACC = "sw_acc"

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // ---------------------------------------------------------- провайдер ИИ

    /** Выбранный провайдер (Gemini, OpenAI, OpenRouter, Ollama…). */
    fun provider(c: Context): Providers.Provider =
        Providers.byId(sp(c).getString(K_PROVIDER, null))

    fun setProvider(c: Context, id: String) = sp(c).edit().putString(K_PROVIDER, id).apply()

    /** Ключ хранится отдельно для каждого провайдера — не затирается при переключении. */
    fun apiKey(c: Context, p: Providers.Provider = provider(c)): String {
        val own = sp(c).getString("key_${p.id}", null)?.trim().orEmpty()
        if (own.isNotEmpty()) return own
        // ключ из версии 2.0 считаем ключом Gemini
        return if (p.id == "gemini") sp(c).getString(K_API, "")?.trim().orEmpty() else ""
    }

    fun setApiKey(c: Context, v: String, p: Providers.Provider = provider(c)) =
        sp(c).edit().putString("key_${p.id}", v.trim()).apply()

    /** Название модели: сохранённое пользователем или первая из списка провайдера. */
    fun model(c: Context, p: Providers.Provider = provider(c)): String {
        val saved = sp(c).getString("model_${p.id}", null)?.trim().orEmpty()
        return saved.ifEmpty { p.defaultModel }
    }

    fun setModel(c: Context, v: String, p: Providers.Provider = provider(c)) =
        sp(c).edit().putString("model_${p.id}", v.trim()).apply()

    /** Адрес сервера: свой (для Ollama, LM Studio, прокси) или адрес провайдера. */
    fun baseUrl(c: Context, p: Providers.Provider = provider(c)): String {
        val saved = sp(c).getString("url_${p.id}", null)?.trim().orEmpty()
        return saved.ifEmpty { p.baseUrl }
    }

    fun setBaseUrl(c: Context, v: String, p: Providers.Provider = provider(c)) =
        sp(c).edit().putString("url_${p.id}", v.trim()).apply()

    // -------------------------------------------------------------- остальное

    fun ttsOn(c: Context): Boolean = sp(c).getBoolean(K_TTS, true)
    fun setTtsOn(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_TTS, v).apply()

    /** Голосовая активация по умолчанию включена: «Джарвис» должен работать всегда. */
    fun wakeOn(c: Context): Boolean = sp(c).getBoolean(K_WAKE, true)
    fun setWakeOn(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_WAKE, v).apply()

    /**
     * Шумоподавление микрофона (NoiseSuppressor + эхоподавление + автоусиление).
     * По умолчанию включено; реально работает, если прошивка умеет эти эффекты.
     */
    fun noiseSuppress(c: Context): Boolean = sp(c).getBoolean(K_NOISE, true)
    fun setNoiseSuppress(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_NOISE, v).apply()

    /** Баланс между скоростью wake-word/Wi‑Fi и расходом батареи. */
    fun energyMode(c: Context): Energy.Mode =
        Energy.Mode.byId(sp(c).getInt(K_ENERGY, Energy.Mode.DEFAULT.id))

    fun setEnergyMode(c: Context, mode: Energy.Mode) =
        sp(c).edit().putInt(K_ENERGY, mode.id).apply()

    /** Насколько быстро служба должна слышать «Джарвис» (ценой заряда). */
    fun wakeSensitivity(c: Context): Energy.Sensitivity =
        Energy.Sensitivity.byId(sp(c).getInt(K_SENSITIVITY, Energy.Sensitivity.DEFAULT.id))

    fun setWakeSensitivity(c: Context, v: Energy.Sensitivity) =
        sp(c).edit().putInt(K_SENSITIVITY, v.id).apply()

    /** Когда Джарвис последний раз услышал своё имя (0 — не слышал). */
    fun lastWakeAt(c: Context): Long = sp(c).getLong(K_LAST_WAKE, 0L)

    fun setLastWakeAt(c: Context, v: Long) = sp(c).edit().putLong(K_LAST_WAKE, v).apply()

    fun saidHello(c: Context): Boolean = sp(c).getBoolean(K_HELLO, false)
    fun setSaidHello(c: Context) = sp(c).edit().putBoolean(K_HELLO, true).apply()

    /** До какого момента служба «спит» (команда «спи 10 минут»). */
    fun snoozeUntil(c: Context): Long = sp(c).getLong(K_SNOOZE, 0L)
    fun setSnoozeUntil(c: Context, v: Long) = sp(c).edit().putLong(K_SNOOZE, v).apply()

    fun bootHintShown(c: Context): Boolean = sp(c).getBoolean(K_BOOT_HINT, false)
    fun setBootHintShown(c: Context) = sp(c).edit().putBoolean(K_BOOT_HINT, true).apply()

    // --------------------------------------------------------- непрерывный диалог

    /**
     * После ответа Джарвис продолжает слушать следующую реплику без нового
     * «Джарвис» и возвращается к ожиданию слова только после тишины.
     */
    fun followUp(c: Context): Boolean = sp(c).getBoolean(K_FOLLOW, true)
    fun setFollowUp(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_FOLLOW, v).apply()

    // ---------------------------------------------------- открытый публичный Wi‑Fi

    /**
     * Автовосстановление интернета через видимые сети без пароля.
     * Выключено по умолчанию: пользователь сначала принимает предупреждение
     * об открытых сетях и выдаёт системные разрешения Wi‑Fi/геолокации.
     */
    fun openWifiOn(c: Context): Boolean = sp(c).getBoolean(K_OPEN_WIFI, false)
    fun setOpenWifiOn(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_OPEN_WIFI, v).apply()

    /** Последнее понятное человеку состояние фоновой Wi‑Fi-службы. */
    fun openWifiStatus(c: Context): String = sp(c).getString(
        K_OPEN_WIFI_STATUS,
        "Ожидаю потери интернета."
    ).orEmpty()

    fun setOpenWifiStatus(c: Context, v: String) =
        sp(c).edit().putString(K_OPEN_WIFI_STATUS, v.take(240)).apply()

    /**
     * Сети, переданные Android через WifiNetworkSuggestion. Храним их, чтобы
     * при выключении режима удалить предложения и прекратить автоподключение.
     */
    fun openWifiSuggestions(c: Context): Set<String> =
        sp(c).getStringSet(K_OPEN_WIFI_SUGGESTIONS, emptySet())?.toSet().orEmpty()

    fun setOpenWifiSuggestions(c: Context, values: Set<String>) =
        sp(c).edit().putStringSet(K_OPEN_WIFI_SUGGESTIONS, values.toSet()).apply()

    /** `networkId|SSID` конфигураций, созданных Джарвисом на Android 8–9. */
    fun openWifiLegacyNetworks(c: Context): Set<String> =
        sp(c).getStringSet(K_OPEN_WIFI_LEGACY, emptySet())?.toSet().orEmpty()

    fun setOpenWifiLegacyNetworks(c: Context, values: Set<String>) =
        sp(c).edit().putStringSet(K_OPEN_WIFI_LEGACY, values.toSet()).apply()

    // ------------------------------------------------------------- звонки

    /** Две SIM: при звонке всегда выбирать первую (SIM 1), без системного вопроса. */
    fun callSimFirst(c: Context): Boolean = sp(c).getBoolean(K_CALL_SIM, true)
    fun setCallSimFirst(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_CALL_SIM, v).apply()

    // ---------------------------------------------------------- автоответчик

    /** Автоответчик в мессенджерах: по умолчанию выключен — включается явно. */
    fun autoReply(c: Context): Boolean = sp(c).getBoolean(K_AUTO, false)
    fun setAutoReply(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_AUTO, v).apply()

    /** Отвечать, только когда экран выключен (владелец не читает чат сам). */
    fun autoReplyScreenOff(c: Context): Boolean = sp(c).getBoolean(K_AUTO_SCREEN, true)
    fun setAutoReplyScreenOff(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_AUTO_SCREEN, v).apply()

    /** Подставлять геолокацию владельца, когда спрашивают «где ты». */
    fun autoReplyLoc(c: Context): Boolean = sp(c).getBoolean(K_AUTO_LOC, true)
    fun setAutoReplyLoc(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_AUTO_LOC, v).apply()

    /** Озвучивать вслух, что Джарвис ответил (и о чём спрашивали). */
    fun autoReplyVoice(c: Context): Boolean = sp(c).getBoolean(K_AUTO_VOICE, false)
    fun setAutoReplyVoice(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_AUTO_VOICE, v).apply()

    /** Личные правила владельца для автоответов («если зовут гулять — я занят»). */
    fun autoReplyRules(c: Context): String = sp(c).getString(K_AUTO_RULES, "").orEmpty()
    fun setAutoReplyRules(c: Context, v: String) =
        sp(c).edit().putString(K_AUTO_RULES, v.trim()).apply()

    /** Добавляет ещё одно правило автоответа (каждое с новой строки). */
    fun addAutoReplyRule(c: Context, rule: String) {
        val r = rule.trim().trimEnd('.', ',', '!', '?', ' ')
        if (r.isBlank()) return
        val all = (autoReplyRules(c) + "\n" + r).lines().filter { it.isNotBlank() }
            .distinct().joinToString("\n")
        setAutoReplyRules(c, all)
    }

    /**
     * Подсказки автоответчика («почему пропустил») показываем не чаще раза
     * в день — иначе каждое сообщение дёргало бы владельца.
     */
    fun autoHintPosted(c: Context): Boolean {
        val day = System.currentTimeMillis() / 86_400_000L
        return sp(c).getLong(K_AUTO_HINT_DAY, 0L) == day
    }

    fun markAutoHintPosted(c: Context) {
        val day = System.currentTimeMillis() / 86_400_000L
        sp(c).edit().putLong(K_AUTO_HINT_DAY, day).apply()
    }

    // ------------------------------------------------------------------ голос

    /** Профиль голоса: «джарвис», «броня», «пятница»… (см. VoiceProfile). */
    fun voiceId(c: Context): String =
        sp(c).getString(K_VOICE, VoiceProfile.DEFAULT_ID) ?: VoiceProfile.DEFAULT_ID

    fun voiceProfile(c: Context): VoiceProfile.Profile = VoiceProfile.byId(voiceId(c))

    /** Смена профиля сбрасывает ручную подстройку тона и скорости. */
    fun setVoiceId(c: Context, id: String) = sp(c).edit()
        .putString(K_VOICE, id)
        .remove(K_PITCH)
        .remove(K_RATE)
        .apply()

    /** Высота тона: подстроенная вручную или из профиля. */
    fun voicePitch(c: Context): Float =
        sp(c).getFloat(K_PITCH, voiceProfile(c).pitch)

    fun setVoicePitch(c: Context, v: Float) =
        sp(c).edit().putFloat(K_PITCH, VoiceProfile.clampPitch(v)).apply()

    fun voiceRate(c: Context): Float =
        sp(c).getFloat(K_RATE, voiceProfile(c).rate)

    fun setVoiceRate(c: Context, v: Float) =
        sp(c).edit().putFloat(K_RATE, VoiceProfile.clampRate(v)).apply()

    /** Сброс ручной подстройки к значениям профиля. */
    fun resetVoiceTone(c: Context) = sp(c).edit().remove(K_PITCH).remove(K_RATE).apply()

    /** Имя системного голоса, выбранного руками («авто» — пусто). */
    fun voiceName(c: Context): String = sp(c).getString(K_VOICE_NAME, "").orEmpty()
    fun setVoiceName(c: Context, v: String) = sp(c).edit().putString(K_VOICE_NAME, v).apply()

    /** Эффект «брони»: лёгкое эхо поверх речи. */
    fun voiceFx(c: Context): Boolean = sp(c).getBoolean(K_VOICE_FX, false)
    fun setVoiceFx(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_VOICE_FX, v).apply()

    /**
     * Сила эмоций в речи (см. [Emotion.Level]): выключены / слегка /
     * выразительно. По умолчанию — выразительно: ровное чтение одной
     * интонацией звучало как автоответчик.
     */
    fun expression(c: Context): Emotion.Level =
        Emotion.Level.byId(sp(c).getInt(K_EXPRESSION, Emotion.Level.DEFAULT.id))

    fun setExpression(c: Context, level: Emotion.Level) =
        sp(c).edit().putInt(K_EXPRESSION, level.id).apply()

    // ------------------------------------------------- исследования и презентации

    /** Отправлять найденное в приложение Claude, а не в API. */
    fun claudeApp(c: Context): Boolean = sp(c).getBoolean(K_CLAUDE_APP, false)
    fun setClaudeApp(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_CLAUDE_APP, v).apply()

    fun lastDeckUri(c: Context): String = sp(c).getString(K_DECK_URI, "").orEmpty()
    fun lastDeckPath(c: Context): String = sp(c).getString(K_DECK_PATH, "").orEmpty()
    fun lastDeckTopic(c: Context): String = sp(c).getString(K_DECK_TOPIC, "").orEmpty()

    /** Тема, для которой пользователь ещё не выбрал «рассказать» или «видео». */
    fun pendingStudyTopic(c: Context): String = sp(c).getString(K_STUDY_TOPIC, "").orEmpty()
    fun setPendingStudyTopic(c: Context, topic: String) = sp(c).edit().putString(K_STUDY_TOPIC, topic).apply()
    fun clearPendingStudyTopic(c: Context) = sp(c).edit().remove(K_STUDY_TOPIC).apply()

    /** Проактивный просмотр экрана через сервис специальных возможностей. */
    fun screenWatch(c: Context): Boolean = sp(c).getBoolean(K_SCREEN_WATCH, false)
    fun setScreenWatch(c: Context, value: Boolean) = sp(c).edit().putBoolean(K_SCREEN_WATCH, value).apply()

    fun setLastDeck(c: Context, uri: String, path: String, topic: String) = sp(c).edit()
        .putString(K_DECK_URI, uri)
        .putString(K_DECK_PATH, path)
        .putString(K_DECK_TOPIC, topic)
        .apply()

    // -------------------------------------------------------------- секундомер

    fun swRunning(c: Context): Boolean = sp(c).getBoolean(K_SW_RUN, false)
    fun swStartedAt(c: Context): Long = sp(c).getLong(K_SW_START, 0L)
    fun swAccrued(c: Context): Long = sp(c).getLong(K_SW_ACC, 0L)

    fun setStopwatch(c: Context, running: Boolean, startedAt: Long, accrued: Long) = sp(c).edit()
        .putBoolean(K_SW_RUN, running)
        .putLong(K_SW_START, startedAt)
        .putLong(K_SW_ACC, accrued)
        .apply()

    // ------------------------------------------------- ежедневный доклад

    /** Утренний доклад включён (по умолчанию — да). */
    fun briefingMorning(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_MORNING, true)
    fun setBriefingMorning(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_MORNING, v).apply()

    /** Время утреннего доклада, «ЧЧ:ММ». */
    fun briefingMorningTime(c: Context): String =
        sp(c).getString(K_BRIEF_MORNING_TIME, "07:30").orEmpty().ifBlank { "07:30" }

    fun setBriefingMorningTime(c: Context, v: String) =
        sp(c).edit().putString(K_BRIEF_MORNING_TIME, v.trim()).apply()

    fun briefingEvening(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_EVENING, true)
    fun setBriefingEvening(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_EVENING, v).apply()

    fun briefingEveningTime(c: Context): String =
        sp(c).getString(K_BRIEF_EVENING_TIME, "21:00").orEmpty().ifBlank { "21:00" }

    fun setBriefingEveningTime(c: Context, v: String) =
        sp(c).edit().putString(K_BRIEF_EVENING_TIME, v.trim()).apply()

    fun briefingCalendar(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_CALENDAR, true)
    fun setBriefingCalendar(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_CALENDAR, v).apply()

    fun briefingReminders(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_REMINDERS, true)
    fun setBriefingReminders(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_REMINDERS, v).apply()

    fun briefingNotes(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_NOTES, true)
    fun setBriefingNotes(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_NOTES, v).apply()

    fun briefingWeather(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_WEATHER, true)
    fun setBriefingWeather(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_WEATHER, v).apply()

    /** Озвучивать доклад автоматически (иначе — только уведомление). */
    fun briefingVoice(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_VOICE, true)
    fun setBriefingVoice(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_VOICE, v).apply()

    fun quietOn(c: Context): Boolean = sp(c).getBoolean(K_QUIET_ON, true)
    fun setQuietOn(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_QUIET_ON, v).apply()

    fun quietFrom(c: Context): String = sp(c).getString(K_QUIET_FROM, "23:00").orEmpty().ifBlank { "23:00" }
    fun setQuietFrom(c: Context, v: String) = sp(c).edit().putString(K_QUIET_FROM, v.trim()).apply()

    fun quietTo(c: Context): String = sp(c).getString(K_QUIET_TO, "07:00").orEmpty().ifBlank { "07:00" }
    fun setQuietTo(c: Context, v: String) = sp(c).edit().putString(K_QUIET_TO, v.trim()).apply()

    /** Тихие часы с учётом выключателя. */
    fun quiet(c: Context): BriefingParse.Quiet? =
        if (quietOn(c)) BriefingParse.quietOf(quietFrom(c), quietTo(c)) else null

    /** Выбранный пользователем календарь (0 — спросить календарь по умолчанию). */
    fun calendarId(c: Context): Long = sp(c).getLong(K_CALENDAR_ID, 0L)
    fun setCalendarId(c: Context, v: Long) = sp(c).edit().putLong(K_CALENDAR_ID, v).apply()

    /** Считать активные уведомления в докладе (нужен доступ к уведомлениям). */
    fun briefingNotifications(c: Context): Boolean = sp(c).getBoolean(K_BRIEF_NOTIF, false)
    fun setBriefingNotifications(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_BRIEF_NOTIF, v).apply()

    /** События, о которых уже поставлено напоминание «через 15 минут». */
    fun armedEvents(c: Context): Set<String> =
        sp(c).getStringSet(K_ARMED_EVENTS, emptySet()) ?: emptySet()

    fun setArmedEvents(c: Context, v: Set<String>) =
        sp(c).edit().putStringSet(K_ARMED_EVENTS, v).apply()

    /** Когда последний раз показывали доклад (чтобы не повторять дважды). */
    fun lastBriefing(c: Context): Long = sp(c).getLong(K_BRIEF_LAST, 0L)
    fun setLastBriefing(c: Context, v: Long) = sp(c).edit().putLong(K_BRIEF_LAST, v).apply()

    // -------------------------------------------------------------- звонки

    /** Перед звонком называть контакт и номер (по умолчанию — да). */
    fun callShowTarget(c: Context): Boolean = sp(c).getBoolean(K_CALL_SHOW_TARGET, true)
    fun setCallShowTarget(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_CALL_SHOW_TARGET, v).apply()

    /** Докладывать о завершённом звонке (по умолчанию — да). */
    fun callReport(c: Context): Boolean = sp(c).getBoolean(K_CALL_REPORT, true)
    fun setCallReport(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_CALL_REPORT, v).apply()

    // --------------------------------------------------------- анализ экрана

    /** Разрешено ли отправлять снимок экрана внешнему ИИ (по умолчанию — да). */

    /** Приложение оплаты проезда (пакет), которое выбрал сам Джарвис. */
    fun fareApp(c: Context): String = sp(c).getString(K_FARE_APP, "").orEmpty()

    /**
     * Заполнять номер в приложении оплаты автоматически (служба спец.
     * возможностей). Включено по умолчанию: человек хочет нажать одну кнопку.
     */
    fun fareAutofill(c: Context): Boolean = sp(c).getBoolean(K_FARE_AUTOFILL, true)

    fun setFareAutofill(c: Context, on: Boolean) =
        sp(c).edit().putBoolean(K_FARE_AUTOFILL, on).apply()

    /** Объявлять входящие звонки WhatsApp и слушать «ответить/отклонить/положи». */
    fun callAnnounce(c: Context): Boolean = sp(c).getBoolean(K_CALL_ANNOUNCE, true)

    fun setCallAnnounce(c: Context, on: Boolean) =
        sp(c).edit().putBoolean(K_CALL_ANNOUNCE, on).apply()

    fun setFareApp(c: Context, pkg: String) =
        sp(c).edit().putString(K_FARE_APP, pkg).apply()

    /** Последний номер оплаты: пригодится, если валидатор не читается. */
    fun lastFareCode(c: Context): String = sp(c).getString(K_FARE_CODE, "").orEmpty()

    fun setLastFareCode(c: Context, code: String) =
        sp(c).edit().putString(K_FARE_CODE, code).apply()

    /** Номер маршрута, прочитанный с валидатора (если попал в кадр). */
    fun lastFareRoute(c: Context): String = sp(c).getString(K_FARE_ROUTE, "").orEmpty()

    fun setLastFareRoute(c: Context, route: String) =
        sp(c).edit().putString(K_FARE_ROUTE, route).apply()

    /** Разрешено ли Джарвису смотреть камерой по команде (один кадр). */
    fun cameraLook(c: Context): Boolean = sp(c).getBoolean(K_CAMERA_LOOK, true)

    fun setCameraLook(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_CAMERA_LOOK, v).apply()

    fun screenSendImage(c: Context): Boolean = sp(c).getBoolean(K_SCREEN_SEND, true)
    fun setScreenSendImage(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_SCREEN_SEND, v).apply()

    fun screenLastMode(c: Context): String =
        sp(c).getString(K_SCREEN_LAST_MODE, VisionPrompt.Mode.SHORT.name).orEmpty()

    fun setScreenLastMode(c: Context, v: String) =
        sp(c).edit().putString(K_SCREEN_LAST_MODE, v).apply()

    // ------------------------------------------------------ сеть Джарвисов

    fun netEnabled(c: Context): Boolean = sp(c).getBoolean(K_NET_ENABLED, false)
    fun setNetEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean(K_NET_ENABLED, v).apply()

    /** Имя этого устройства в сети («Телефон Алекса»). */
    /**
     * До какого времени очередь сети уже переслана.
     *
     * После перезапуска второй телефон заново присылал всю очередь — и
     * Джарвис зачитывал её как журнал. Теперь пересылаем только то, что
     * появилось позже этой отметки.
     */
    fun netQueueFrom(c: Context): Long = sp(c).getLong(K_NET_QUEUE_FROM, 0L)

    fun setNetQueueFrom(c: Context, at: Long) =
        sp(c).edit().putLong(K_NET_QUEUE_FROM, at).apply()

    /** Короткая памятка о последнем голосовом: что и кому ушло (переживает перезапуск). */
    fun netVoiceMemo(c: Context): String = sp(c).getString("net_voice_memo", "").orEmpty()

    fun setNetVoiceMemo(c: Context, v: String) =
        sp(c).edit().putString("net_voice_memo", v.take(200)).apply()

    fun netDeviceName(c: Context): String =
        sp(c).getString(K_NET_NAME, "").orEmpty().ifBlank { android.os.Build.MODEL ?: "Джарвис" }

    fun setNetDeviceName(c: Context, v: String) =
        sp(c).edit().putString(K_NET_NAME, v.trim()).apply()

    /** Разрешено ли отвечать на запросы о состоянии (заряд, сеть). */
    fun netShareStatus(c: Context): Boolean = sp(c).getBoolean(K_NET_SHARE, true)
    fun setNetShareStatus(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_NET_SHARE, v).apply()

    /** Разрешено ли второму Джарвису просить действия: сигнал, фонарик. */
    fun netAllowActions(c: Context): Boolean = sp(c).getBoolean(K_NET_ACTIONS, true)
    fun setNetAllowActions(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_NET_ACTIONS, v).apply()

    /** TCP-порт узла сети. */
    fun netPort(c: Context): Int = sp(c).getInt(K_NET_PORT, 47811)

    /**
     * Полное управление по сети: подключённому устройству разрешено выполнять
     * ЛЮБЫЕ команды (не только «заряд/фонарик/сигнал»). Включено по умолчанию:
     * без этого сеть Джарвисов — только справочное табло.
     */
    fun netFullControl(c: Context): Boolean = sp(c).getBoolean(K_NET_FULL, true)

    fun setNetFullControl(c: Context, on: Boolean) =
        sp(c).edit().putBoolean(K_NET_FULL, on).apply()

    /**
     * Глобальное подключение: в приглашение попадает внешний адрес, а не
     * локальный. Нужен проброс порта или «белый» IP — см. [NetGlobal.explain].
     */
    /**
     * Открывать порт на роутере по UPnP сам — чтобы глобальное подключение
     * работало без ручного проброса.
     */
    fun netUpnp(c: Context): Boolean = sp(c).getBoolean(K_NET_UPNP, false)

    /**
     * Сеть через защищённый туннель (Tailscale/WireGuard).
     *
     * Включено по умолчанию: это единственный способ, который не требует
     * трогать роутер и работает из любой сети.
     */
    fun netTunnel(c: Context): Boolean = sp(c).getBoolean(K_NET_TUNNEL, true)

    fun setNetTunnel(c: Context, on: Boolean) =
        sp(c).edit().putBoolean(K_NET_TUNNEL, on).apply()

    fun setNetUpnp(c: Context, on: Boolean) =
        sp(c).edit().putBoolean(K_NET_UPNP, on).apply()

    /** Когда последний раз пробовали открыть порт на роутере. */
    fun netUpnpAt(c: Context): Long = sp(c).getLong(K_NET_UPNP_AT, 0L)

    fun setNetUpnpAt(c: Context, at: Long) = sp(c).edit().putLong(K_NET_UPNP_AT, at).apply()

    /** Что роутер ответил в прошлый раз (для экрана сети). */
    fun netUpnpStatus(c: Context): String = sp(c).getString(K_NET_UPNP_STATUS, "").orEmpty()

    fun setNetUpnpStatus(c: Context, text: String) =
        sp(c).edit().putString(K_NET_UPNP_STATUS, text).apply()

    fun netGlobal(c: Context): Boolean = sp(c).getBoolean(K_NET_GLOBAL, false)

    fun setNetGlobal(c: Context, on: Boolean) =
        sp(c).edit().putBoolean(K_NET_GLOBAL, on).apply()
    fun setNetPort(c: Context, v: Int) = sp(c).edit().putInt(K_NET_PORT, v).apply()

    // ------------------------------------------------------------ обновления

    /** Проверять обновления при запуске (раз в сутки). */
    fun updateAuto(c: Context): Boolean = sp(c).getBoolean(K_UPDATE_AUTO, true)

    /**
     * Обновляться сразу: скачать новую версию и открыть установщик без
     * вопросов. По умолчанию включено — так просил владелец.
     */
    fun updateAutoInstall(c: Context): Boolean = sp(c).getBoolean(K_UPDATE_INSTALL, true)

    fun setUpdateAutoInstall(c: Context, on: Boolean) =
        sp(c).edit().putBoolean(K_UPDATE_INSTALL, on).apply()
    fun setUpdateAuto(c: Context, v: Boolean) =
        sp(c).edit().putBoolean(K_UPDATE_AUTO, v).apply()

    fun updateLastCheck(c: Context): Long = sp(c).getLong(K_UPDATE_LAST, 0L)
    fun setUpdateLastCheck(c: Context, v: Long) =
        sp(c).edit().putLong(K_UPDATE_LAST, v).apply()

    /** Версия, от которой пользователь отказался («позже» до следующего запуска). */
    fun updateSkipVersion(c: Context): String =
        sp(c).getString(K_UPDATE_SKIP, "").orEmpty()

    fun setUpdateSkipVersion(c: Context, v: String) =
        sp(c).edit().putString(K_UPDATE_SKIP, v).apply()

    /** Свой источник обновлений (URL JSON). Пусто — стандартный GitHub. */
    fun updateUrl(c: Context): String = sp(c).getString(K_UPDATE_URL, "").orEmpty()

    fun setUpdateUrl(c: Context, v: String) =
        sp(c).edit().putString(K_UPDATE_URL, v.trim()).apply()
}
