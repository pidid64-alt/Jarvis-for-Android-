package kz.jarvis.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Cloud neural speech using the user's separately stored OpenAI provider key. */
object NeuralTts {
    private val main = Handler(Looper.getMainLooper())

    fun synthesize(context: Context, text: String, callback: (File?) -> Unit) {
        val key = Prefs.apiKey(context, Providers.byId("openai"))
        if (key.isBlank()) {
            main.post { callback(null) }
            return
        }
        Thread {
            var result: File? = null
            var connection: HttpURLConnection? = null
            try {
                connection = URL("https://api.openai.com/v1/audio/speech").openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $key")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", "audio/mpeg")
                val body = JSONObject()
                    .put("model", "gpt-4o-mini-tts")
                    .put("voice", "onyx")
                    .put("input", text.take(1_200))
                    .put("instructions", "Говори по-русски естественно, тепло и уверенно. Голос взрослый, спокойный и выразительный; чёткая артикуляция, умеренный темп, без роботизированной интонации. Не имитируй конкретных людей или персонажей.")
                    .put("response_format", "mp3")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                if (connection.responseCode !in 200..299) throw IllegalStateException("OpenAI TTS HTTP ${connection.responseCode}")
                val bytes = connection.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8_192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 8 * 1024 * 1024) throw IllegalStateException("TTS response too large")
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
                if (bytes.isEmpty()) throw IllegalStateException("Empty TTS response")
                result = File.createTempFile("jarvis-neural-", ".mp3", context.cacheDir).apply { writeBytes(bytes) }
            } catch (_: Exception) {
                result?.delete()
                result = null
            } finally {
                connection?.disconnect()
            }
            val ready = result
            main.post { callback(ready) }
        }.start()
    }
}
