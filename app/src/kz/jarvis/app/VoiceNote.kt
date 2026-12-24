package kz.jarvis.app

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Голосовые сообщения между Джарвисами: запись WAV через AudioRecord,
 * воспроизведение через MediaPlayer. Без библиотек — заголовок WAV пишем сами.
 */
object VoiceNote {

    private const val SAMPLE_RATE = 16_000
    private const val MAX_SECONDS = 15

    /** Записывает до [seconds] секунд моно 16 кГц и возвращает WAV. */
    fun recordWav(seconds: Int): ByteArray? {
        val dur = seconds.coerceIn(1, MAX_SECONDS)
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val bufSize = maxOf(minBuf, SAMPLE_RATE / 2)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize * 2
            )
        } catch (e: Exception) {
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            try { record.release() } catch (e: Exception) { }
            return null
        }
        val pcm = ByteArrayOutputStream(SAMPLE_RATE * 2 * dur)
        val buffer = ByteArray(bufSize)
        try {
            record.startRecording()
            val deadline = System.currentTimeMillis() + dur * 1000L
            var total = 0
            while (System.currentTimeMillis() < deadline) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) break
                pcm.write(buffer, 0, read)
                total += read
                if (total > SAMPLE_RATE * 2 * MAX_SECONDS) break
            }
        } catch (e: Exception) {
            return null
        } finally {
            try { record.stop() } catch (e: Exception) { }
            try { record.release() } catch (e: Exception) { }
        }
        val data = pcm.toByteArray()
        if (data.size < SAMPLE_RATE / 2) return null      // меньше четверти секунды — пусто
        return wav(data)
    }

    /** Заголовок WAV (RIFF) для PCM 16 бит моно. */
    fun wav(pcm: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(pcm.size + 44)
        val byteRate = SAMPLE_RATE * 2
        fun le32(v: Int) = byteArrayOf(
            (v and 0xFF).toByte(), (v shr 8 and 0xFF).toByte(),
            (v shr 16 and 0xFF).toByte(), (v shr 24 and 0xFF).toByte()
        )
        fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), (v shr 8 and 0xFF).toByte())
        out.write("RIFF".toByteArray())
        out.write(le32(36 + pcm.size))
        out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray())
        out.write(le32(16))
        out.write(le16(1))            // PCM
        out.write(le16(1))            // каналов
        out.write(le32(SAMPLE_RATE))
        out.write(le32(byteRate))
        out.write(le16(2))            // выравнивание блока
        out.write(le16(16))           // бит на сэмпл
        out.write("data".toByteArray())
        out.write(le32(pcm.size))
        out.write(pcm)
        return out.toByteArray()
    }

    /** Плавно проигрывает WAV-файл; [onDone] — когда закончил или сорвался. */
    fun play(c: Context, file: File, onDone: () -> Unit = {}) {
        val player = try {
            MediaPlayer()
        } catch (e: Exception) {
            onDone()
            return
        }
        try {
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                try { it.release() } catch (e: Exception) { }
                onDone()
            }
            player.setOnErrorListener { p, _, _ ->
                try { p.release() } catch (e: Exception) { }
                onDone()
                true
            }
            player.prepare()
            SpeechState.begin()
            player.start()
        } catch (e: Exception) {
            try { player.release() } catch (e2: Exception) { }
            onDone()
        }
    }

    /** Сохраняет полученное голосовое во внутреннюю папку и возвращает файл. */
    fun save(c: Context, bytes: ByteArray, name: String): File? = try {
        val dir = File(c.filesDir, "voice_notes").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\w.-]"), "_").take(40)
        val file = File(dir, "note_$safe.wav")
        file.writeBytes(bytes)
        file
    } catch (e: Exception) {
        null
    }
}
