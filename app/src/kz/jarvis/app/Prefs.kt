package kz.jarvis.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object Prefs {
    private const val NAME = "jarvis"
    private const val K_API = "api_key"           // легаси: ключ Gemini из версии 2.0
    private const val K_PROVIDER = "provider"
    private const val K_TTS = "tts_on"
    private const val K_WAKE = "wake_on"
    private const val K_NOISE = "noise_suppressor"
    private const val K_ENERGY = "energy_mode"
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
    private const val K_AUTO_LOG_SANITIZED = "auto_reply_log_sanitized_v1"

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

    // секундомер
    private const val K_SW_RUN = "sw_run"
    private const val K_SW_START = "sw_start"
    private const val K_SW_ACC = "sw_acc"

    // School Mode — opt-in only; cloud upload is independently consented.
    private const val K_SCHOOL_ENABLED = "school_enabled"
    private const val K_SCHOOL_UPLOAD = "school_auto_upload"
    private const val K_SCHOOL_VOICE = "school_voice_response"
    private const val K_SCHOOL_HISTORY = "school_history"
    private const val K_SCHOOL_START = "school_start_minute"
    private const val K_SCHOOL_END = "school_end_minute"
    private const val K_SCHOOL_ZONE = "school_timezone"
    private const val K_MEMORY_ENABLED = "memory_enabled"
    private const val K_SCHOOL_EXTERNAL_CAMERA = "school_external_camera"
    private const val K_SCHOOL_CAMERA_SINCE = "school_camera_monitor_since"
    private const val K_SCHOOL_CAMERA_SEEN = "school_camera_seen_ids"

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // ---------------------------------------------------------- провайдер ИИ

    /** Выбранный провайдер (Gemini, OpenAI, OpenRouter, Ollama…). */
    fun provider(c: Context): Providers.Provider =
        Providers.byId(sp(c).getString(K_PROVIDER, null))

    fun setProvider(c: Context, id: String) = sp(c).edit().putString(K_PROVIDER, id).apply()

    /** Ключ хранится отдельно для каждого провайдера — не затирается при переключении. */
    @Synchronized
    fun apiKey(c: Context, p: Providers.Provider = provider(c)): String {
        val prefs = sp(c)
        val secureName = "secure_key_${p.id}"
        val encrypted = prefs.getString(secureName, null)
        if (!encrypted.isNullOrBlank()) return runCatching { SecretStore.decrypt(encrypted) }.getOrDefault("")

        // Однократная миграция ключей старых версий из открытого SharedPreferences.
        val legacy = prefs.getString("key_${p.id}", null)?.trim().orEmpty()
            .ifEmpty { if (p.id == "gemini") prefs.getString(K_API, "")?.trim().orEmpty() else "" }
        if (legacy.isEmpty()) return ""
        return runCatching {
            val sealed = SecretStore.encrypt(legacy)
            val editor = prefs.edit().putString(secureName, sealed).remove("key_${p.id}")
            if (p.id == "gemini") editor.remove(K_API)
            editor.apply()
            legacy
        }.getOrElse {
            // Не оставляем открытый секрет, даже если миграция на устройстве невозможна.
            val editor = prefs.edit().remove("key_${p.id}")
            if (p.id == "gemini") editor.remove(K_API)
            editor.apply()
            ""
        }
    }

    @Synchronized
    fun setApiKey(c: Context, v: String, p: Providers.Provider = provider(c)): Boolean {
        val prefs = sp(c)
        val value = v.trim()
        if (value.isEmpty()) {
            val editor = prefs.edit().remove("secure_key_${p.id}").remove("key_${p.id}")
            if (p.id == "gemini") editor.remove(K_API)
            editor.apply()
            return true
        }
        val encrypted = runCatching { SecretStore.encrypt(value) }.getOrElse { return false }
        prefs.edit().putString("secure_key_${p.id}", encrypted).remove("key_${p.id}")
            .apply()
        return true
    }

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

    /** Encrypts optional local-history payloads with the same non-exportable Keystore key. */
    fun encryptLocalData(value: String): String? = runCatching { SecretStore.encrypt(value) }.getOrNull()
    fun decryptLocalData(value: String): String = runCatching { SecretStore.decrypt(value) }.getOrDefault("")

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

    fun autoLogSanitized(c: Context): Boolean = sp(c).getBoolean(K_AUTO_LOG_SANITIZED, false)
    fun markAutoLogSanitized(c: Context) = sp(c).edit().putBoolean(K_AUTO_LOG_SANITIZED, true).apply()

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

    fun memoryEnabled(c: Context): Boolean = sp(c).getBoolean(K_MEMORY_ENABLED, false)
    fun setMemoryEnabled(c: Context, enabled: Boolean) = sp(c).edit().putBoolean(K_MEMORY_ENABLED, enabled).apply()

    // -------------------------------------------------------------- School Mode

    fun schoolEnabled(c: Context): Boolean = sp(c).getBoolean(K_SCHOOL_ENABLED, false)
    fun setSchoolEnabled(c: Context, value: Boolean) = sp(c).edit().putBoolean(K_SCHOOL_ENABLED, value).apply()
    fun schoolAutoUpload(c: Context): Boolean = sp(c).getBoolean(K_SCHOOL_UPLOAD, false)
    fun setSchoolAutoUpload(c: Context, value: Boolean) = sp(c).edit().putBoolean(K_SCHOOL_UPLOAD, value).apply()
    fun schoolVoiceResponse(c: Context): Boolean = sp(c).getBoolean(K_SCHOOL_VOICE, false)
    fun setSchoolVoiceResponse(c: Context, value: Boolean) = sp(c).edit().putBoolean(K_SCHOOL_VOICE, value).apply()
    fun schoolHistory(c: Context): Boolean = sp(c).getBoolean(K_SCHOOL_HISTORY, false)
    fun setSchoolHistory(c: Context, value: Boolean) {
        sp(c).edit().putBoolean(K_SCHOOL_HISTORY, value).apply()
        if (!value) SchoolHistoryStore.clear(c)
    }
    fun schoolExternalCamera(c: Context): Boolean = sp(c).getBoolean(K_SCHOOL_EXTERNAL_CAMERA, false)
    fun setSchoolExternalCamera(c: Context, value: Boolean) = sp(c).edit().putBoolean(K_SCHOOL_EXTERNAL_CAMERA, value).apply()
    fun schoolCameraMonitorSince(c: Context): Long = sp(c).getLong(K_SCHOOL_CAMERA_SINCE, 0L)
    fun setSchoolCameraMonitorSince(c: Context, value: Long) = sp(c).edit().putLong(K_SCHOOL_CAMERA_SINCE, value).apply()
    fun schoolCameraSeen(c: Context): Set<String> = sp(c).getStringSet(K_SCHOOL_CAMERA_SEEN, emptySet())?.toSet().orEmpty()
    fun markSchoolCameraSeen(c: Context, uri: String) {
        val updated = (schoolCameraSeen(c).toList() + uri).takeLast(100).toSet()
        sp(c).edit().putStringSet(K_SCHOOL_CAMERA_SEEN, updated).apply()
    }
    fun schoolStart(c: Context): Int = sp(c).getInt(K_SCHOOL_START, SchoolSchedule.DEFAULT_START_MINUTES)
    fun setSchoolStart(c: Context, value: Int) = sp(c).edit().putInt(K_SCHOOL_START, value.coerceIn(0, 1439)).apply()
    fun schoolEnd(c: Context): Int = sp(c).getInt(K_SCHOOL_END, SchoolSchedule.DEFAULT_END_MINUTES)
    fun setSchoolEnd(c: Context, value: Int) = sp(c).edit().putInt(K_SCHOOL_END, value.coerceIn(1, 1440)).apply()
    fun schoolZone(c: Context): String = sp(c).getString(K_SCHOOL_ZONE, SchoolSchedule.DEFAULT_ZONE)
        ?.takeIf { runCatching { java.time.ZoneId.of(it) }.isSuccess } ?: SchoolSchedule.DEFAULT_ZONE
    fun setSchoolZone(c: Context, value: String) {
        val safeZone = runCatching { java.time.ZoneId.of(value).id }.getOrDefault(SchoolSchedule.DEFAULT_ZONE)
        sp(c).edit().putString(K_SCHOOL_ZONE, safeZone).apply()
    }

    // -------------------------------------------------------------- секундомер

    fun swRunning(c: Context): Boolean = sp(c).getBoolean(K_SW_RUN, false)
    fun swStartedAt(c: Context): Long = sp(c).getLong(K_SW_START, 0L)
    fun swAccrued(c: Context): Long = sp(c).getLong(K_SW_ACC, 0L)

    fun setStopwatch(c: Context, running: Boolean, startedAt: Long, accrued: Long) = sp(c).edit()
        .putBoolean(K_SW_RUN, running)
        .putLong(K_SW_START, startedAt)
        .putLong(K_SW_ACC, accrued)
        .apply()
}

/** API-ключи шифруются AES/GCM ключом, который не экспортируется из Android Keystore. */
private object SecretStore {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "kz.jarvis.api-keys.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    @Synchronized
    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    @Synchronized
    fun decrypt(value: String): String {
        val payload = Base64.decode(value, Base64.NO_WRAP)
        require(payload.size > 12) { "Неверный формат зашифрованного ключа" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
        return cipher.doFinal(payload.copyOfRange(12, payload.size)).toString(Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
