package kz.jarvis.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Анализ снимка экрана мультимодальной моделью выбранного провайдера.
 *
 * Работает только если пользователь разрешил отправку изображений
 * (настройка «Отправлять снимок экрана в ИИ»). Ключ, адрес и модель берутся
 * из тех же настроек, что и обычные вопросы, — дублирующих настроек нет.
 */
object Vision {

    /** Можно ли отправлять снимок внешнему ИИ. */
    fun externalAllowed(c: Context): Boolean = Prefs.screenSendImage(c)

    /**
     * Синхронный анализ (вызывать из фонового потока).
     * Возвращает готовый текст ответа или человеческое описание ошибки.
     */
    fun analyze(
        c: Context,
        mode: VisionPrompt.Mode,
        jpeg: ByteArray,
        userSaid: String,
        source: VisionPrompt.Source = VisionPrompt.Source.SCREEN
    ): String {
        val what = if (source == VisionPrompt.Source.CAMERA) "Кадр с камеры" else "Снимок экрана"
        if (jpeg.isEmpty()) return "$what не получился, сэр."
        if (jpeg.size > VisionPrompt.MAX_IMAGE_BYTES) {
            return "$what слишком большой (${jpeg.size / 1024} КБ) — попробуйте ещё раз."
        }
        if (!externalAllowed(c)) {
            return "Отправка изображений внешнему ИИ выключена, сэр. Включите её в настройках — " +
                "без неё я не смогу посмотреть."
        }
        if (!Llm.ready(c)) return Llm.missingKeyText(c)

        val p = Prefs.provider(c)
        val key = Prefs.apiKey(c, p)
        val model = Prefs.model(c, p)
        val base = Prefs.baseUrl(c, p)
        val b64 = java.util.Base64.getEncoder().encodeToString(jpeg)
        val system = VisionPrompt.system(mode, source)
        val question = VisionPrompt.question(mode, userSaid, source)
        return ask(c, system, question, b64)
    }

    /**
     * Произвольный вопрос по кадру — тем же провайдером и с теми же
     * разрешениями. Так оплата проезда просит у модели не «опиши экран», а
     * конкретно пятизначный номер валидатора.
     */
    fun ask(c: Context, system: String, question: String, b64: String): String {
        if (!externalAllowed(c)) {
            return "Отправка изображений внешнему ИИ выключена, сэр. Включите её в настройках — " +
                "без неё я не смогу посмотреть."
        }
        if (!Llm.ready(c)) return Llm.missingKeyText(c)
        val p = Prefs.provider(c)
        val key = Prefs.apiKey(c, p)
        val model = Prefs.model(c, p)
        val base = Prefs.baseUrl(c, p)
        return try {
            when (p.api) {
                Providers.Api.GEMINI -> gemini(base, key, model, system, question, b64)
                Providers.Api.OPENAI -> openAi(base, key, model, system, question, b64)
                Providers.Api.ANTHROPIC -> anthropic(base, key, model, system, question, b64)
            }
        } catch (e: Exception) {
            "Связь с моделью оборвалась: ${e.message?.take(120) ?: "ошибка сети"}"
        }
    }

    /** Удобная обёртка: кадр + свои инструкции. */
    fun ask(c: Context, jpeg: ByteArray, system: String, question: String): String {
        if (jpeg.isEmpty()) return "Кадр не получился, сэр."
        if (jpeg.size > VisionPrompt.MAX_IMAGE_BYTES) {
            return "Кадр слишком большой (${jpeg.size / 1024} КБ) — попробуйте ещё раз."
        }
        val b64 = java.util.Base64.getEncoder().encodeToString(jpeg)
        return ask(c, system, question, b64)
    }

    // ---------------------------------------------------------- провайдеры

    private fun gemini(base: String, key: String, model: String, system: String, q: String, b64: String): String {
        val body = LlmRequests.geminiVisionBody(system, q, b64)
        val raw = post(
            LlmRequests.geminiUrl(base, model), body,
            mapOf("x-goog-api-key" to key)
        )
        return parse(raw) { json ->
            val parts = json.optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
            val sb = StringBuilder()
            if (parts != null) for (i in 0 until parts.length()) sb.append(parts.optJSONObject(i)?.optString("text").orEmpty())
            sb.toString()
        }
    }

    private fun openAi(base: String, key: String, model: String, system: String, q: String, b64: String): String {
        val body = LlmRequests.openAiVisionBody(model, system, q, b64)
        val headers = HashMap<String, String>()
        if (key.isNotBlank()) {
            headers["Authorization"] = "Bearer $key"
            headers["x-api-key"] = key
        }
        val raw = post(LlmRequests.openAiUrl(base), body, headers)
        return parse(raw) { json ->
            json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?.optString("content").orEmpty()
        }
    }

    private fun anthropic(base: String, key: String, model: String, system: String, q: String, b64: String): String {
        val body = LlmRequests.anthropicVisionBody(model, system, q, b64)
        val raw = post(
            LlmRequests.anthropicUrl(base), body,
            mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")
        )
        return parse(raw) { json ->
            val blocks = json.optJSONArray("content")
            val sb = StringBuilder()
            if (blocks != null) for (i in 0 until blocks.length()) {
                val b = blocks.optJSONObject(i) ?: continue
                if (b.optString("type") == "text") sb.append(b.optString("text"))
            }
            sb.toString()
        }
    }

    // ------------------------------------------------------------- запрос

    private fun post(url: String, body: String, headers: Map<String, String>): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(text).optJSONObject("error")?.optString("message").orEmpty()
                } catch (e: Exception) {
                    ""
                }
                val hint = when (code) {
                    401, 403 -> " — проверьте API-ключ в настройках"
                    404 -> " — проверьте адрес и название модели"
                    413 -> " — снимок слишком большой, попробуйте ещё раз"
                    429 -> " — лимит запросов исчерпан"
                    else -> ""
                }
                throw IllegalStateException("HTTP $code: ${msg.take(200).ifBlank { "ошибка сервера" }}$hint")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(raw: String, extract: (JSONObject) -> String): String {
        if (raw.isBlank()) return "Модель не ответила, сэр."
        return try {
            val text = extract(JSONObject(raw)).trim()
            if (text.isEmpty()) "Модель не увидела ничего полезного на экране, сэр." else text
        } catch (e: Exception) {
            "Не смог разобрать ответ модели: ${e.message?.take(120)}"
        }
    }

    /** Умеет ли выбранная модель смотреть картинки (подсказка в интерфейсе). */
    fun providerHint(c: Context): String {
        val p = Prefs.provider(c)
        val model = Prefs.model(c, p).lowercase()
        val likely = when (p.api) {
            Providers.Api.GEMINI -> true
            Providers.Api.ANTHROPIC -> model.contains("claude-3") || model.contains("claude-so") ||
                model.contains("claude-4") || model.contains("sonnet") || model.contains("haiku")
            Providers.Api.OPENAI -> model.contains("gpt-4") || model.contains("vision") ||
                model.contains("gpt-5") || model.contains("o4") || model.contains("llava")
        }
        return if (likely) {
            "Модель «${p.name} · ${Prefs.model(c, p)}» поддерживает изображения."
        } else {
            "Похоже, модель «${p.name} · ${Prefs.model(c, p)}» не принимает изображения. " +
                "Выберите мультимодальную модель в настройках."
        }
    }
}
