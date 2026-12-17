package kz.jarvis.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future
import android.util.Base64

/**
 * Клиент Google Gemini (`:generateContent`). Системный промпт и тело запроса
 * берутся из [Persona] и [LlmRequests] — там же они у остальных провайдеров.
 */
object GeminiClient {

    private val executor = Executors.newSingleThreadExecutor()

    /** Асинхронный запрос. cb вызывается в фоновом потоке — вызывающий сам переводит в UI. */
    fun chatAsync(
        key: String,
        model: String,
        history: List<Pair<Boolean, String>>,
        text: String,
        baseUrl: String = Providers.ALL[0].baseUrl,
        cb: (String) -> Unit
    ) {
        executor.execute {
            val answer = try {
                chat(baseUrl, key, model, history, text)
            } catch (e: Exception) {
                "Сэр, связь с сервером оборвалась: ${e.message ?: "неизвестная ошибка"}"
            }
            cb(answer)
        }
    }

    /** Быстрый тест ключа. Возвращает null при успехе, иначе текст ошибки. */
    fun ping(
        key: String,
        model: String,
        baseUrl: String = Providers.ALL[0].baseUrl
    ): String? = try {
        val answer = chat(baseUrl, key, model, emptyList(), "Ответь ровно одним словом: работает")
        if (answer.startsWith("Ошибка")) answer else null
    } catch (e: Exception) {
        e.message ?: "ошибка сети"
    }

    /** Синхронный запрос со своим системным промптом (для презентаций). */
    fun complete(
        baseUrl: String,
        key: String,
        model: String,
        system: String,
        text: String,
        maxTokens: Int
    ): String = try {
        chat(baseUrl, key, model, emptyList(), text, system, maxTokens)
    } catch (e: Exception) {
        "Сэр, связь с сервером оборвалась: ${e.message ?: "неизвестная ошибка"}"
    }

    /** Multimodal School Mode request. Image is already resized/JPEG-encoded by the caller. */
    fun analyzeImageAsync(
        key: String,
        model: String,
        baseUrl: String,
        imageJpeg: ByteArray,
        instruction: String,
        cb: (String) -> Unit
    ): Future<*> {
        require(key.isNotBlank()) { "Сначала укажите Gemini API key в настройках провайдера." }
        require(imageJpeg.isNotEmpty() && imageJpeg.size <= 6 * 1024 * 1024) {
            "Изображение должно быть не больше 6 МБ после сжатия."
        }
        require(model.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "Неверное имя модели Gemini." }
        return executor.submit {
            val answer = try {
                analyzeImage(baseUrl, key, model, imageJpeg, instruction)
            } catch (e: Exception) {
                "UPLOAD FAILED: ${e.message?.take(180) ?: "ошибка сети"}"
            }
            cb(answer)
        }
    }

    private fun analyzeImage(
        baseUrl: String,
        key: String,
        model: String,
        imageJpeg: ByteArray,
        instruction: String
    ): String {
        val endpoint = URL(LlmRequests.geminiUrl(baseUrl, model))
        require(endpoint.protocol.equals("https", ignoreCase = true)) {
            "Для Gemini разрешены только HTTPS endpoints."
        }
        val encoded = Base64.encodeToString(imageJpeg, Base64.NO_WRAP)
        val parts = org.json.JSONArray()
            .put(JSONObject().put("text", instruction))
            .put(JSONObject().put("inline_data", JSONObject()
                .put("mime_type", "image/jpeg")
                .put("data", encoded)))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", org.json.JSONArray()
                .put(JSONObject().put("text", "Ты внимательный педагог. Объясняй материал по-русски, шаг за шагом, не выдумывай неразборчивый текст."))))
            .put("contents", org.json.JSONArray().put(JSONObject()
                .put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.3).put("maxOutputTokens", 1200))
            .toString().toByteArray(Charsets.UTF_8)

        val conn = endpoint.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val message = runCatching {
                    JSONObject(raw).getJSONObject("error").optString("message")
                }.getOrDefault("HTTP $code").take(240)
                return "UPLOAD FAILED: Gemini HTTP $code — $message"
            }
            val candidates = JSONObject(raw).optJSONArray("candidates")
            val answer = candidates?.optJSONObject(0)?.optJSONObject("content")
                ?.optJSONArray("parts")?.let { responseParts ->
                    (0 until responseParts.length()).joinToString("") {
                        responseParts.optJSONObject(it)?.optString("text").orEmpty()
                    }.trim()
                }.orEmpty()
            return answer.ifEmpty { "Gemini не вернул текстовый ответ." }
        } finally {
            conn.disconnect()
        }
    }

    private fun chat(
        baseUrl: String,
        key: String,
        model: String,
        history: List<Pair<Boolean, String>>,
        text: String,
        system: String = Persona.live(),
        maxTokens: Int = 600
    ): String {
        val endpoint = URL(LlmRequests.geminiUrl(baseUrl, model))
        EndpointSecurity.validate(endpoint)
        val conn = endpoint.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", key)

            val bytes = LlmRequests.geminiBody(system, history, text, maxTokens)
                .toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() } ?: ""

            if (code !in 200..299) {
                val msg = try {
                    JSONObject(raw).getJSONObject("error").optString("message")
                } catch (e: Exception) {
                    raw.take(200).ifBlank { "HTTP $code" }
                }
                val hint = if (code == 400 || code == 401 || code == 403)
                    " — проверьте API-ключ в настройках" else ""
                return "Ошибка API ($code): ${msg.take(300)}$hint"
            }

            return try {
                val candidates = JSONObject(raw).optJSONArray("candidates")
                if (candidates == null || candidates.length() == 0) "Пустой ответ модели"
                else {
                    val parts = candidates.getJSONObject(0)
                        .getJSONObject("content").optJSONArray("parts")
                    val sb = StringBuilder()
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            sb.append(parts.getJSONObject(i).optString("text"))
                        }
                    }
                    val out = sb.toString().trim()
                    if (out.isEmpty()) "Модель промолчала, сэр" else out
                }
            } catch (e: Exception) {
                "Не смог разобрать ответ модели: ${e.message}"
            }
        } finally {
            conn.disconnect()
        }
    }
}
