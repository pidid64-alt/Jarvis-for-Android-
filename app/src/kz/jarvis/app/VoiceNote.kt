package kz.jarvis.app

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Голосовые сообщения между Джарвисами.
 *
 * Раньше голосовое уходило несжатым WAV (32 КБ на секунду), потом ещё и в
 * base64 (+33%): пять секунд — это 213 КБ в одном кадре, отсюда и «очень
 * медленно». Теперь речь кодируется AAC-LC 24 кбит/с прямо на телефоне
 * (MediaCodec, никаких библиотек): те же пять секунд — около 20 КБ в base64,
 * в десять раз меньше. Если кодека в системе нет — честный откат на WAV.
 *
 * Воспроизведение — MediaPlayer, он понимает и ADTS (.aac), и WAV.
 */
object VoiceNote {

    private const val SAMPLE_RATE = 16_000
    private const val MAX_SECONDS = 15

    /** 24 кбит/с для речи: разборчиво и в разы меньше WAV. */
    private const val AAC_BITRATE = 24_000

    /** Индекс частоты 16 кГц в заголовке ADTS. */
    private const val ADTS_RATE_INDEX = 8

    /** Готовое голосовое: байты, формат и длительность. */
    data class Clip(val bytes: ByteArray, val format: String, val ext: String, val seconds: Int) {
        /** Размер для отправки после base64 (+33%). */
        fun wireSize(): Int = bytes.size + bytes.size / 3 + 4
    }

    /**
     * Записать голосовое: сначала AAC, при неудаче — WAV.
     *
     * Каждый шаг пишется в журнал: если у человека «нет отправки», по строкам
     * видно, где именно встало — микрофон, кодек или сеть.
     */
    fun recordClip(c: Context?, seconds: Int): Clip? {
        val dur = seconds.coerceIn(1, MAX_SECONDS)
        val startedAt = System.currentTimeMillis()
        val aac = try { recordAac(dur) } catch (e: Throwable) { null }
        if (aac != null && aac.size > 200) {
            note(c, "запись: AAC, ${aac.size / 1024} КБ за ${System.currentTimeMillis() - startedAt} мс")
            return Clip(aac, "aac", "aac", dur)
        }
        note(c, "запись: AAC не вышел за ${System.currentTimeMillis() - startedAt} мс, пробую WAV")
        val wav = recordWav(dur)
        if (wav == null) {
            note(c, "запись: микрофон не дал данных (разрешение или занят)")
            return null
        }
        note(c, "запись: WAV, ${wav.size / 1024} КБ")
        return Clip(wav, "wav", "wav", dur)
    }

    private fun note(c: Context?, line: String) {
        if (c == null) return
        try { AutoLog.add(c, "сеть: $line") } catch (e: Throwable) { }
    }

    // ------------------------------------------------- отложенное голосовое

    /** Голосовое, которое не удалось отправить: лежит и ждёт связи. */
    data class Stashed(val bytes: ByteArray, val format: String, val deviceId: String, val seconds: Int)

    private const val STASH_FILE = "pending_voice.bin"

    /** Отложить голосовое до появления связи (файл + сведения). */
    fun stash(c: Context, clip: Clip, deviceId: String): Boolean = try {
        java.io.File(c.filesDir, STASH_FILE).writeBytes(clip.bytes)
        c.getSharedPreferences("jarvis_voice_stash", Context.MODE_PRIVATE).edit()
            .putString("fmt", clip.format)
            .putString("dev", deviceId)
            .putInt("sec", clip.seconds)
            .apply()
        note(c, "голосовое отложено до связи с $deviceId (${clip.bytes.size / 1024} КБ)")
        true
    } catch (e: Exception) {
        false
    }

    /** Что лежит отложенным (null — ничего). */
    fun stashed(c: Context): Stashed? {
        return try {
            val file = java.io.File(c.filesDir, STASH_FILE)
            if (!file.exists() || file.length() < 100) {
                null
            } else {
                val sp = c.getSharedPreferences("jarvis_voice_stash", Context.MODE_PRIVATE)
                val dev = sp.getString("dev", "").orEmpty()
                if (dev.isBlank()) {
                    null
                } else {
                    Stashed(
                        file.readBytes(),
                        sp.getString("fmt", "wav") ?: "wav",
                        dev,
                        sp.getInt("sec", 5)
                    )
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    fun clearStash(c: Context) {
        try { java.io.File(c.filesDir, STASH_FILE).delete() } catch (e: Exception) { }
        try {
            c.getSharedPreferences("jarvis_voice_stash", Context.MODE_PRIVATE).edit().clear().apply()
        } catch (e: Exception) { }
    }

    /**
     * AAC-LC в контейнере ADTS.
     *
     * ADTS-заголовок дописываем сами (7 байт на кадр) — так файл играет любой
     * плеер, и не нужен ни mp4-контейнер, ни сторонняя библиотека.
     */
    fun recordAac(seconds: Int): ByteArray? {
        val dur = seconds.coerceIn(1, MAX_SECONDS)
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, SAMPLE_RATE / 2) * 2
            )
        } catch (e: Exception) {
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            try { record.release() } catch (e: Exception) { }
            return null
        }
        var codec: MediaCodec? = null
        return try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1
            ).apply {
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC
                )
                setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec = enc
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            val out = ByteArrayOutputStream(AAC_BITRATE / 8 * dur)
            val pcm = ByteArray(4096)
            val info = MediaCodec.BufferInfo()
            record.startRecording()
            val deadline = System.currentTimeMillis() + dur * 1000L
            var inputDone = false
            val hardStop = deadline + 4_000
            while (System.currentTimeMillis() < hardStop) {
                if (!inputDone) {
                    val inIdx = enc.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val input = enc.getInputBuffer(inIdx)
                        if (input == null) {
                            enc.queueInputBuffer(inIdx, 0, 0, 0, 0)
                        } else {
                            val read = if (System.currentTimeMillis() < deadline) {
                                record.read(pcm, 0, minOf(pcm.size, input.capacity()))
                            } else -1
                            if (read > 0) {
                                input.clear()
                                input.put(pcm, 0, read)
                                enc.queueInputBuffer(inIdx, 0, read, 0, 0)
                            } else {
                                enc.queueInputBuffer(
                                    inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            }
                        }
                    }
                }
                var finished = false
                while (true) {
                    val outIdx = enc.dequeueOutputBuffer(info, 5_000)
                    if (outIdx >= 0) {
                        val buf = enc.getOutputBuffer(outIdx)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buf != null && info.size > 0 && !config) {
                            val data = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.get(data, 0, info.size)
                            out.write(adtsHeader(data.size))
                            out.write(data)
                        }
                        enc.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            finished = true
                            break
                        }
                        if (inputDone) continue
                        break
                    }
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                    break // INFO_TRY_AGAIN_LATER
                }
                if (finished) break
            }
            val bytes = out.toByteArray()
            if (bytes.size > 200) bytes else null
        } catch (e: Throwable) {
            null
        } finally {
            try { record.stop() } catch (e: Exception) { }
            try { record.release() } catch (e: Exception) { }
            try { codec?.stop() } catch (e: Throwable) { }
            try { codec?.release() } catch (e: Throwable) { }
        }
    }

    /**
     * Сколько байт уйдёт в сеть для [seconds] секунд: полезная нагрузка плюс
     * base64 (+33%). По этой цифре видно, что даёт AAC.
     */
    fun wireEstimate(seconds: Int, bitrate: Int = AAC_BITRATE): Int {
        val raw = seconds.coerceAtLeast(0) * bitrate / 8
        return raw + raw / 3 + 4
    }

    /** ADTS-заголовок для кадра AAC-LC, моно, 16 кГц. */
    fun adtsHeader(frameSize: Int): ByteArray {
        val len = frameSize + 7
        val channelConfig = 1
        val profile = 1 // AAC-LC = 1 в ADTS
        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            ((profile shl 6) or (ADTS_RATE_INDEX shl 2) or (channelConfig shr 2)).toByte(),
            ((channelConfig and 3 shl 6) or (len shr 11)).toByte(),
            ((len shr 3) and 0xFF).toByte(),
            ((len and 7 shl 5) or 0x1F).toByte(),
            0xFC.toByte()
        )
    }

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

    /** Последнее полученное голосовое: чтобы можно было проверить, что оно играет. */
    fun lastFile(c: Context): File? = try {
        val dir = File(c.filesDir, "voice_notes")
        dir.listFiles()?.filter { it.isFile && it.length() > 200 }
            ?.maxByOrNull { it.lastModified() }
    } catch (e: Exception) {
        null
    }

    /** Сохраняет полученное голосовое во внутреннюю папку и возвращает файл. */
    fun save(c: Context, bytes: ByteArray, name: String, ext: String = "wav"): File? = try {
        val dir = File(c.filesDir, "voice_notes").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\w.-]"), "_").take(40)
        val clean = if (ext == "aac") "aac" else "wav"
        val file = File(dir, "note_$safe.$clean")
        file.writeBytes(bytes)
        file
    } catch (e: Exception) {
        null
    }
}
