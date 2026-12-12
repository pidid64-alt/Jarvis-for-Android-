package kz.jarvis.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Озвучка ответов. Тембр берётся из [Voice]: профиль «Джарвис» (низкий тон),
 * «Броня», «Агент», «Пятница» или системный голос без обработки. Интонация —
 * из [Emotion]: фраза режется на куски, у каждого свой тон, темп, громкость и
 * пауза, поэтому слышно радость, тревогу, вопрос или иронию, а не ровное чтение.
 *
 * Если настройки голоса поменялись (голосовой командой или в настройках),
 * [Voice.revision] увеличивается — и следующая фраза звучит уже по-новому,
 * перезапускать службу не нужно.
 */
class TtsController(
    context: Context,
    private val onState: (Int) -> Unit,
    /** Вызывается, когда движок поднялся: список голосов уже доступен. */
    private val onReady: () -> Unit = {}
) : TextToSpeech.OnInitListener {

    companion object {
        const val STATE_IDLE = 0
        const val STATE_SPEAKING = 1
        // HayaiTTS is an Android TextToSpeech engine, not an in-process SDK.
        // Selecting its service here lets Jarvis use its downloaded offline voices.
        private const val HAYAI_ENGINE = "dev.ahmedmohamed.hayaitts"
    }

    private val ctx = context.applicationContext
    private var tts: TextToSpeech? = null
    private var chain: SpeechChain? = null
    private var appliedRevision = -1
    private var cloudPlayer: MediaPlayer? = null
    private var cloudGeneration = 0

    /** Колбэк владельца текущей фразы: позовём, когда она договорена. */
    private var pendingDone: (() -> Unit)? = null

    var ready = false
        private set
    var enabled = true

    init {
        // Prefer HayaiTTS when installed; otherwise preserve Android's default
        // engine. The explicit package visibility query is declared in the manifest.
        val hayaiInstalled = try {
            val intent = android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
                .setPackage(HAYAI_ENGINE)
            ctx.packageManager.queryIntentServices(intent, 0).isNotEmpty()
        } catch (_: Exception) {
            false
        }
        tts = if (hayaiInstalled) TextToSpeech(ctx, this, HAYAI_ENGINE) else TextToSpeech(ctx, this)
    }

    override fun onInit(status: Int) {
        val russianAvailable = tts?.setLanguage(Locale("ru", "RU"))?.let {
            it != TextToSpeech.LANG_MISSING_DATA && it != TextToSpeech.LANG_NOT_SUPPORTED
        } == true
        // Some third-party engines (including HayaiTTS builds) expose usable
        // Voice entries even when setLanguage(ru-RU) reports unsupported. Let
        // the selected Voice drive synthesis in that case instead of disabling TTS.
        val hasVoices = try { !tts?.voices.isNullOrEmpty() } catch (_: Exception) { false }
        ready = status == TextToSpeech.SUCCESS && (russianAvailable || hasVoices)
        if (!russianAvailable) tts?.language = Locale.US
        tts?.let { engine ->
            chain = SpeechChain(engine).apply {
                onStart = {
                    SpeechState.begin()
                    onState(STATE_SPEAKING)
                }
                onFinish = {
                    // держим состояние «говорю» до конца ВСЕЙ фразы, вместе с
                    // паузами между кусками: иначе микрофон службы успел бы
                    // услышать собственный голос Джарвиса
                    SpeechState.end()
                    onState(STATE_IDLE)
                    dialogFinished()
                }
            }
        }
        refresh()
        try { onReady() } catch (e: Exception) { }
    }

    /** Применяет текущий профиль голоса (можно звать сколько угодно). */
    fun refresh() {
        val t = tts ?: return
        try {
            Voice.apply(ctx, t)
            appliedRevision = Voice.revision
        } catch (e: Exception) { }
    }

    /** Список системных голосов для экрана настроек. */
    fun systemVoices(): List<Pair<String, String>> = Voice.list(tts)

    /**
     * Озвучивает ответ: интонация собирается из текста, либо берётся [mood]
     * (команды «скажи радостно: …»).
     */
    fun speak(text: String, mood: Emotion.Mood? = null, onDone: () -> Unit = {}) {
        val t = text.take(1200)
        val useNeural = Prefs.neuralTtsOn(ctx)
        if ((!ready && !useNeural) || !enabled || t.isBlank()) {
            onDone()
            return
        }
        if (useNeural) {
            // Сначала останавливаем предыдущую озвучку, затем закрепляем новый callback.
            stopCloudPlayer()
            chain?.stop()
            pendingDone = onDone
            val generation = ++cloudGeneration
            NeuralTts.synthesize(ctx, t) { file ->
                if (generation != cloudGeneration) {
                    file?.delete()
                    return@synthesize
                }
                if (file == null) {
                    pendingDone = null
                    speakLocal(t, mood, onDone)
                } else {
                    playCloud(file, t, mood, onDone, generation)
                }
            }
            return
        }
        speakLocal(t, mood, onDone)
    }

    private fun speakLocal(text: String, mood: Emotion.Mood?, onDone: () -> Unit) {
        if (!ready) { onDone(); return }
        if (appliedRevision != Voice.revision) refresh()
        // Some TTS engines stop or reset their queue at sentence-final dots.
        // Strip only full-stop runs for speech; keep the displayed/history text intact,
        // and preserve decimal points such as 3.14.
        val spoken = text.replace(Regex("\\.{1,}(?=\\s|[!?…]|$)"), "")
        val plan = Emotion.plan(spoken, Prefs.voicePitch(ctx), Prefs.voiceRate(ctx), Prefs.expression(ctx), mood)
        val c = chain
        if (c == null || plan.isEmpty()) { onDone(); return }
        c.speak(plan)
        pendingDone = onDone
    }

    private fun playCloud(file: java.io.File, text: String, mood: Emotion.Mood?, onDone: () -> Unit, generation: Int) {
        try {
            val player = MediaPlayer()
            cloudPlayer = player
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            player.setDataSource(file.absolutePath)
            player.setOnPreparedListener {
                if (generation != cloudGeneration) { releaseCloudPlayer(file); return@setOnPreparedListener }
                SpeechState.begin()
                onState(STATE_SPEAKING)
                try { it.start() } catch (_: Exception) { fallbackLocal(file, text, mood, onDone, generation) }
            }
            player.setOnCompletionListener {
                releaseCloudPlayer(file)
                SpeechState.end()
                onState(STATE_IDLE)
                dialogFinished()
            }
            player.setOnErrorListener { _, _, _ ->
                fallbackLocal(file, text, mood, onDone, generation)
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            fallbackLocal(file, text, mood, onDone, generation)
        }
    }

    private fun fallbackLocal(file: java.io.File, text: String, mood: Emotion.Mood?, onDone: () -> Unit, generation: Int) {
        if (generation != cloudGeneration) return
        releaseCloudPlayer(file)
        SpeechState.end()
        onState(STATE_IDLE)
        pendingDone = null
        speakLocal(text, mood, onDone)
    }

    private fun releaseCloudPlayer(file: java.io.File? = null) {
        try { cloudPlayer?.setOnCompletionListener(null); cloudPlayer?.setOnErrorListener(null); cloudPlayer?.release() } catch (_: Exception) { }
        cloudPlayer = null
        try { file?.delete() } catch (_: Exception) { }
    }

    private fun stopCloudPlayer() {
        cloudGeneration++
        try { cloudPlayer?.stop() } catch (_: Exception) { }
        releaseCloudPlayer()
        SpeechState.end()
    }

    /** Прервать озвучку (если что-то звучало — владелец получит колбэк). */
    fun stop() {
        stopCloudPlayer()
        chain?.stop()
        dialogFinished()
        onState(STATE_IDLE)
    }

    fun shutdown() {
        stopCloudPlayer()
        chain?.stop()
        chain = null
        try { tts?.stop() } catch (e: Exception) { }
        try { tts?.shutdown() } catch (e: Exception) { }
        tts = null
        ready = false
        pendingDone = null
    }

    private fun dialogFinished() {
        val d = pendingDone
        pendingDone = null
        d?.invoke()
    }
}
