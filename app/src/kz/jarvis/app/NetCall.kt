package kz.jarvis.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue

/**
 * Созвон в сети Джарвисов: один телефон показывает экран, оба слышат друг друга.
 *
 * Устройство: канал уже есть и уже шифрован ([NetHub]), поэтому здесь только
 * две петли — кадры экрана и голос. Экран берём у [ScreenCaptureService]
 * (MediaProjection, разрешение спрашивает система), голос — AudioRecord и
 * AudioTrack в режиме разговора, с эхоподавлением, если оно есть в телефоне.
 *
 * Состояние видно экрану [NetCallActivity]: он опрашивает [state] и [frameSeq].
 */
object NetCall {

    @Volatile
    var state: NetStream.State = NetStream.State.IDLE
        private set

    /** С кем созвон. */
    @Volatile
    var peerId: String = ""
        private set

    @Volatile
    var peerName: String = ""
        private set

    /** Кто показывает экран: тот, кто позвал. */
    @Volatile
    var sharingScreen: Boolean = false
        private set

    /** Номер последнего пришедшего кадра: экран перерисовывается по нему. */
    @Volatile
    var frameSeq: Int = 0
        private set

    @Volatile
    var lastFrame: ByteArray? = null
        private set

    @Volatile
    var lastFrameAt: Long = 0L
        private set

    @Volatile
    var muted: Boolean = false
        private set

    /** Ошибка для экрана: «нет разрешения на экран», «нет микрофона». */
    @Volatile
    var lastError: String = ""
        private set

    private var startedAt = 0L
    private var lastSentAt = 0L
    private var media = NetStream.pick(0, 0)

    private var screenThread: Thread? = null
    private var micThread: Thread? = null
    private var playThread: Thread? = null
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var echo: AcousticEchoCanceler? = null
    private var noise: NoiseSuppressor? = null
    private val incoming = ArrayBlockingQueue<ByteArray>(60)

    fun isBusy(): Boolean = state != NetStream.State.IDLE

    // ------------------------------------------------------------ управление

    /** Позвать второе устройство: экран этого телефона + голос в обе стороны. */
    fun invite(c: Context, deviceId: String, name: String): String {
        val ctx = c.applicationContext
        if (isBusy()) return NetStream.busySpeech()
        val conn = NetHub.conn(deviceId) ?: return NetStream.offlineSpeech(name)
        reset()
        peerId = deviceId
        peerName = name
        state = NetStream.State.CALLING
        startedAt = System.currentTimeMillis()
        val sent = conn.send(
            NetProtocol.make(
                NetProtocol.Type.CALL_INVITE, NetStore.deviceId(ctx), deviceId,
                mapOf(NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
            )
        )
        if (!sent) {
            reset()
            return NetStream.offlineSpeech(name)
        }
        AutoLog.add(ctx, "созвон: приглашаю «$name»")
        startScreenSharing(ctx)
        return NetStream.inviteSpeech(name)
    }

    /** Принять входящий вызов. */
    fun accept(c: Context): String {
        val ctx = c.applicationContext
        if (state != NetStream.State.RINGING) return "Нечего принимать, сэр."
        val conn = NetHub.conn(peerId) ?: return NetStream.offlineSpeech(peerName)
        conn.send(
            NetProtocol.make(
                NetProtocol.Type.CALL_ACCEPT, NetStore.deviceId(ctx), peerId,
                mapOf(NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
            )
        )
        state = NetStream.State.ACTIVE
        startAudio(ctx)
        AutoLog.add(ctx, "созвон: принял «$peerName»")
        return NetStream.connectedSpeech(peerName)
    }

    /** Отклонить входящий. */
    fun decline(c: Context): String {
        val ctx = c.applicationContext
        val who = peerName
        if (state != NetStream.State.RINGING && state != NetStream.State.CALLING) {
            return "Созвона нет, сэр."
        }
        NetHub.conn(peerId)?.send(
            NetProtocol.make(
                NetProtocol.Type.CALL_DECLINE, NetStore.deviceId(ctx), peerId,
                mapOf(NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
            )
        )
        reset()
        return NetStream.declinedSpeech(who.ifBlank { "узел" })
    }

    /** Положить трубку. */
    fun hangUp(c: Context): String {
        val ctx = c.applicationContext
        val who = peerName.ifBlank { "узел" }
        NetHub.conn(peerId)?.send(
            NetProtocol.make(
                NetProtocol.Type.CALL_END, NetStore.deviceId(ctx), peerId,
                mapOf(NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
            )
        )
        reset()
        return NetStream.endedSpeech(who)
    }

    fun toggleMute() {
        muted = !muted
    }

    /** Пришёл вызов от другого устройства. */
    fun onInviteFrame(c: Context, from: String, name: String) {
        val ctx = c.applicationContext
        if (isBusy()) {
            NetHub.conn(from)?.send(
                NetProtocol.make(
                    NetProtocol.Type.CALL_DECLINE, NetStore.deviceId(ctx), from,
                    mapOf(NetProtocol.Field.NAME to Prefs.netDeviceName(ctx))
                )
            )
            return
        }
        peerId = from
        peerName = name.ifBlank { "другой Джарвис" }
        sharingScreen = true
        state = NetStream.onInvite(NetStream.State.IDLE)
        startedAt = System.currentTimeMillis()
        AutoLog.add(ctx, "созвон: входящий от «$peerName»")
        try {
            if (Prefs.ttsOn(ctx)) Speaker.once(ctx, NetStream.incomingSpeech(peerName))
        } catch (e: Throwable) { }
        // уведомление ведёт прямо на экран звонка: приняв вызов, человек сразу
        // видит картинку, а не список устройств
        Notify.incomingCall(ctx, peerName)
        try { NetCallActivity.open(ctx) } catch (e: Throwable) { }
    }

    fun onAcceptFrame(c: Context, from: String) {
        if (from != peerId) return
        if (state == NetStream.State.CALLING || state == NetStream.State.RINGING) {
            state = NetStream.State.ACTIVE
            startAudio(c.applicationContext)
            AutoLog.add(c, "созвон: «$peerName» принял")
        }
    }

    fun onDeclineFrame(c: Context, from: String) {
        if (from != peerId) return
        val who = peerName
        reset()
        AutoLog.add(c, "созвон: «$who» отклонил")
        try {
            if (Prefs.ttsOn(c)) Speaker.once(c, NetStream.declinedSpeech(who))
        } catch (e: Throwable) { }
    }

    fun onEndFrame(c: Context, from: String) {
        if (from != peerId) return
        val who = peerName
        reset()
        AutoLog.add(c, "созвон: завершён «$who»")
        try {
            if (Prefs.ttsOn(c)) Speaker.once(c, NetStream.endedSpeech(who))
        } catch (e: Throwable) { }
    }

    /** Пришёл кадр экрана. */
    fun onScreenFrame(from: String, jpeg: ByteArray?, seq: Int) {
        if (from != peerId || state != NetStream.State.ACTIVE) return
        if (jpeg == null || jpeg.size < 100) return
        lastFrame = jpeg
        lastFrameAt = System.currentTimeMillis()
        framesReceived++
        if (seq > 0) frameSeq = seq else frameSeq++
    }

    /** Пришёл кусок голоса. */
    fun onAudioFrame(from: String, pcm: ByteArray?) {
        if (from != peerId || state != NetStream.State.ACTIVE) return
        if (pcm == null || pcm.isEmpty()) return
        // если очередь переполнена — старые куски уже не нужны, звук важнее свежий
        if (incoming.remainingCapacity() == 0) incoming.poll()
        try { incoming.offer(pcm) } catch (e: Throwable) { }
    }

    // -------------------------------------------------------------- экран

    /**
     * Начать показ экрана. Разрешение выдаёт система; если его нет —
     * созвон всё равно состоится, только без картинки (и мы говорим об этом).
     */
    fun startScreenSharing(c: Context) {
        val ctx = c.applicationContext
        sharingScreen = true
        val service = ScreenCaptureService.instance
        if (service == null) {
            lastError = NetStream.noScreenSpeech()
            AutoLog.add(ctx, "созвон: служба снимка экрана не запущена")
            return
        }
        val metrics = ctx.resources.displayMetrics
        media = NetStream.pick(metrics.widthPixels, metrics.heightPixels)
        stopScreenLoop()
        val thread = Thread({
            while (isBusy() && sharingScreen) {
                val now = System.currentTimeMillis()
                if (NetStream.frameDue(now, lastSentAt, media.fps)) {
                    lastSentAt = now
                    // кадр под созвон: 540 точек и 45 % — иначе он не влезает в
                    // предел сети и второй телефон не видит ничего
                    service.capture({ jpeg -> sendFrame(ctx, jpeg) }, 400, media.width, media.quality)
                }
                try { Thread.sleep(120) } catch (e: InterruptedException) { return@Thread }
            }
        }, "jarvis-call-screen")
        thread.isDaemon = true
        screenThread = thread
        thread.start()
        AutoLog.add(ctx, "созвон: показываю экран, ${media.width}x${media.height}, ${media.fps} кадр/с")
    }

    private fun sendFrame(ctx: Context, jpeg: ByteArray?) {
        if (jpeg == null) {
            emptyFrames++
            return
        }
        if (NetStream.frameTooBig(jpeg.size)) {
            tooBigFrames++
            if (!warnedTooBig) {
                warnedTooBig = true
                AutoLog.add(
                    ctx,
                    "созвон: кадр ${jpeg.size / 1024} КБ больше предела " +
                        "(${NetStream.MAX_FRAME_BYTES / 1024} КБ) — пропускаю"
                )
            }
            return
        }
        val conn = NetHub.conn(peerId) ?: return
        val seq = ++sentSeq
        val sent = conn.send(
            NetProtocol.make(
                NetProtocol.Type.SCREEN_FRAME, NetStore.deviceId(ctx), peerId,
                mapOf(
                    NetProtocol.Field.IMAGE to Base64.getEncoder().encodeToString(jpeg),
                    NetProtocol.Field.SEQ to "$seq"
                )
            )
        )
        if (sent) {
            framesSent++
            lastFrameBytes = jpeg.size
        }
    }

    private var sentSeq = 0

    // ---------------------------------------------- счётчики для экрана звонка
    // Без них «не видно экрана» — догадка; с ними видно, где именно пусто:
    // кадр не снялся, не влез в предел или не дошёл.

    /** Сколько кадров экрана реально ушло в сеть. */
    @Volatile var framesSent: Int = 0
        private set

    /** Сколько кадров экрана принято от второго телефона. */
    @Volatile var framesReceived: Int = 0
        private set

    /** Кадров не было вовсе (экран не меняется / нет разрешения). */
    @Volatile var emptyFrames: Int = 0
        private set

    /** Кадров не отправлено из-за размера. */
    @Volatile var tooBigFrames: Int = 0
        private set

    @Volatile var lastFrameBytes: Int = 0
        private set

    private var warnedTooBig = false

    /** Система не дала разрешение на показ экрана — второй телефон об этом узнает. */
    @Volatile var deniedScreenHint: Boolean = false
        private set

    /** Кадры не влезают в предел сети — видно и на экране, и в журнале. */
    val tooBigFramesHint: Boolean get() = tooBigFrames > 0

    /** Отметить, что система не разрешила показ экрана. */
    fun noteScreenDenied(c: Context) {
        deniedScreenHint = true
        lastError = NetStream.noScreenSpeech()
        AutoLog.add(c, "созвон: система не дала разрешение на показ экрана")
    }

    private fun stopScreenLoop() {
        val t = screenThread
        screenThread = null
        try { t?.interrupt() } catch (e: Throwable) { }
    }

    // -------------------------------------------------------------- голос

    private fun startAudio(ctx: Context) {
        stopAudio()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        try {
            am?.mode = AudioManager.MODE_IN_COMMUNICATION
            am?.isSpeakerphoneOn = true
        } catch (e: Throwable) { }
        val mic = Thread({ micLoop(ctx) }, "jarvis-call-mic")
        mic.isDaemon = true
        micThread = mic
        mic.start()
        val play = Thread({ playLoop(ctx) }, "jarvis-call-play")
        play.isDaemon = true
        playThread = play
        play.start()
        AutoLog.add(ctx, "созвон: голос включён")
    }

    private fun micLoop(ctx: Context) {
        val minBuf = AudioRecord.getMinBufferSize(
            NetStream.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            lastError = "Микрофон недоступен: телефон не дал буфер записи."
            return
        }
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, NetStream.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, NetStream.audioChunkBytes() * 4)
            )
        } catch (e: Throwable) {
            lastError = "Микрофон недоступен: ${e.message?.take(60)}"
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            try { rec.release() } catch (e: Throwable) { }
            lastError = "Микрофон занят другим приложением."
            return
        }
        record = rec
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echo = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                noise = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
            }
        } catch (e: Throwable) { }
        val chunk = ByteArray(NetStream.audioChunkBytes())
        try {
            rec.startRecording()
            while (state == NetStream.State.ACTIVE) {
                var filled = 0
                while (filled < chunk.size) {
                    val read = rec.read(chunk, filled, chunk.size - filled)
                    if (read <= 0) break
                    filled += read
                }
                if (filled <= 0) {
                    try { Thread.sleep(20) } catch (e: InterruptedException) { return }
                    continue
                }
                if (muted) continue
                val conn = NetHub.conn(peerId) ?: continue
                val payload = if (filled == chunk.size) chunk else chunk.copyOf(filled)
                conn.send(
                    NetProtocol.make(
                        NetProtocol.Type.AUDIO_FRAME, NetStore.deviceId(ctx), peerId,
                        mapOf(NetProtocol.Field.PCM to Base64.getEncoder().encodeToString(payload))
                    )
                )
            }
        } catch (e: Throwable) {
            lastError = "Голос прервался: ${e.message?.take(60)}"
        } finally {
            try { rec.stop() } catch (e: Throwable) { }
            try { rec.release() } catch (e: Throwable) { }
            try { echo?.release() } catch (e: Throwable) { }
            try { noise?.release() } catch (e: Throwable) { }
            record = null
        }
    }

    private fun playLoop(ctx: Context) {
        val minBuf = AudioTrack.getMinBufferSize(
            NetStream.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return
        val out = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(NetStream.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, NetStream.audioChunkBytes() * 6))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Throwable) {
            return
        }
        track = out
        try {
            out.play()
            while (state == NetStream.State.ACTIVE) {
                val pcm = try { incoming.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) }
                catch (e: InterruptedException) { return } ?: continue
                try { out.write(pcm, 0, pcm.size) } catch (e: Throwable) { }
            }
        } catch (e: Throwable) {
            // звук — не повод ронять созвон
        } finally {
            try { out.stop() } catch (e: Throwable) { }
            try { out.release() } catch (e: Throwable) { }
            track = null
        }
    }

    private fun stopAudio() {
        incoming.clear()
        val m = micThread
        micThread = null
        try { record?.stop() } catch (e: Throwable) { }
        try { m?.interrupt() } catch (e: Throwable) { }
        val p = playThread
        playThread = null
        try { track?.stop() } catch (e: Throwable) { }
        try { p?.interrupt() } catch (e: Throwable) { }
    }

    /** Полный сброс: экран, голос, состояние. */
    fun reset() {
        stopScreenLoop()
        stopAudio()
        val ctx = NetHub.context()
        if (ctx != null) {
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.mode = AudioManager.MODE_NORMAL
                am?.isSpeakerphoneOn = false
            } catch (e: Throwable) { }
        }
        NetHub.context()?.let { try { Notify.cancelCall(it) } catch (e: Throwable) { } }
        state = NetStream.State.IDLE
        peerId = ""
        peerName = ""
        sharingScreen = false
        lastFrame = null
        frameSeq = 0
        muted = false
        sentSeq = 0
        deniedScreenHint = false
        framesSent = 0
        framesReceived = 0
        emptyFrames = 0
        tooBigFrames = 0
        lastFrameBytes = 0
        warnedTooBig = false
        startedAt = 0L
        lastSentAt = 0L
        incoming.clear()
    }

    /** Записать причину для экрана звонка (например «нет разрешения на экран»). */
    fun lastErrorHint(text: String) {
        lastError = text
        val ctx = NetHub.context()
        if (ctx != null) AutoLog.add(ctx, "созвон: $text")
    }

    /** Истёк ли вызов без ответа — и у звонящего, и у принимающего. */
    fun checkTimeout(c: Context) {
        val st = state
        if (st != NetStream.State.CALLING && st != NetStream.State.RINGING) return
        if (NetStream.ringing(System.currentTimeMillis(), startedAt)) return
        val who = peerName
        val from = peerId
        if (st == NetStream.State.RINGING) {
            // мы не ответили — честно сообщаем звонящему, что трубку не взяли
            try {
                NetHub.conn(from)?.send(
                    NetProtocol.make(
                        NetProtocol.Type.CALL_DECLINE, NetStore.deviceId(c), from,
                        mapOf(NetProtocol.Field.NAME to Prefs.netDeviceName(c))
                    )
                )
            } catch (e: Throwable) { }
        }
        reset()
        AutoLog.add(c, "созвон: «$who» — истёк зов")
        try {
            if (Prefs.ttsOn(c)) {
                Speaker.once(c, "«$who» не ответил на созвон, сэр.")
            }
        } catch (e: Throwable) { }
    }
}
