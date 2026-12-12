package kz.jarvis.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** Cloud TTS through Gemini's free-tier Flash-Lite speech model. */
object NeuralTts {
    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions"
    private const val MODEL = "gemini-3.8-flash-lite-tts"
    private val main = Handler(Looper.getMainLooper())

    fun synthesize(context: Context, text: String, callback: (File?) -> Unit) {
        val key = Prefs.apiKey(context, Providers.byId("gemini"))
        if (key.isBlank()) {
            main.post { callback(null) }
            return
        }
        Thread {
            var result: File? = null
            var connection: HttpURLConnection? = null
            try {
                connection = URL(ENDPOINT).openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.connectTimeout = 15_000
                connection.readTimeout = 90_000
                connection.doOutput = true
                connection.setRequestProperty("x-goog-api-key", key)
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val transcript = JSONObject()
                    .put("type", "text")
                    .put("text", text.take(1_200))
                val inputContent = JSONArray().put(transcript)
                val userInput = JSONObject()
                    .put("type", "user_input")
                    .put("content", inputContent)
                val body = JSONObject()
                    .put("model", MODEL)
                    .put("input", JSONArray().put(userInput))
                    .put("response_format", JSONObject().put("type", "audio"))
                    .put("generation_config", JSONObject().put(
                        "speech_config", JSONArray().put(JSONObject().put("voice", "Charon"))
                    ))
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val raw = (if (code in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw IllegalStateException("Gemini TTS HTTP $code: ${raw.take(500)}")

                val root = JSONObject(raw)
                val audioBase64 = findAudioData(root)
                    ?: throw IllegalStateException("Gemini TTS response contained no audio")
                val bytes = Base64.getDecoder().decode(audioBase64)
                if (bytes.isEmpty() || bytes.size > 12 * 1024 * 1024) {
                    throw IllegalStateException("Invalid Gemini TTS audio size")
                }
                result = File.createTempFile("jarvis-gemini-tts-", ".wav", context.cacheDir)
                    .apply { writeBytes(bytes) }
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

    /** REST Interactions API nests audio data under steps[].content[]. */
    private fun findAudioData(root: JSONObject): String? {
        val steps = root.optJSONArray("steps") ?: return null
        for (i in steps.length() - 1 downTo 0) {
            val content = steps.optJSONObject(i)?.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.optJSONObject(j) ?: continue
                val data = part.optString("data").takeIf { it.isNotBlank() } ?: continue
                if (part.optString("type") == "audio" || part.has("mime_type")) return data
            }
        }
        return null
    }
}
