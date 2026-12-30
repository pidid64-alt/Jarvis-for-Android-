package kz.jarvis.app

/**
 * Созвон в сети Джарвисов: экран одного телефона и голос в обе стороны.
 *
 * Как это устроено: телефон-хозяин отдаёт экран кадрами JPEG (MediaProjection
 * уже есть в [ScreenCaptureService]) и голос кусками PCM, а второй телефон
 * показывает картинку и играет звук. Всё идёт через тот же шифрованный канал,
 * что и сообщения (AES-256-GCM), никаких сторонних серверов.
 *
 * Здесь — чистая логика: состояние звонка, куда жмём, с какой частотой и
 * какого размера кадры, что сказать голосом. Файл в scripts/test-logic.sh.
 *
 * Чего нельзя: защищённые окна (банки, пароли) система не отдаёт в снимок
 * экрана — это её ограничение, обходить его нельзя.
 */
object NetStream {

    /** Состояние созвона. */
    enum class State { IDLE, CALLING, RINGING, ACTIVE }

    /** Что именно делает созвон. */
    enum class Phase { NONE, ASKED, SHARING }

    /** Параметры картинки для отправки. */
    data class Media(val width: Int, val height: Int, val quality: Int, val fps: Int)

    /** Чаще двух кадров в секунду не шлём: канал общий с сообщениями. */
    const val MAX_FPS = 2

    /** Кадр больше этого не отправляем — иначе канал забивается. */
    const val MAX_FRAME_BYTES = 220_000

    /** Голос: 16 кГц, моно, 16 бит — как у голосовых сообщений. */
    const val SAMPLE_RATE = 16_000
    const val CHANNEL_BYTES = 2

    /** Куски голоса по 100 мс: 3200 байт на кусок. */
    const val AUDIO_CHUNK_MS = 100

    /** Сколько ждём ответа на созвон, прежде чем сдаться. */
    const val RING_MS = 45_000L

    /**
     * Какой размер картинки отдавать.
     *
     * Экран телефона 1080x2400 в 1.5 кадра в секунду — это мегабайты в минуту,
     * поэтому ширину ужимаем до 540 (текст ещё читается), а качество до 45.
     */
    fun pick(screenWidth: Int, screenHeight: Int, fps: Int = MAX_FPS): Media {
        if (screenWidth <= 0 || screenHeight <= 0) return Media(540, 960, 45, fps.coerceIn(1, MAX_FPS))
        val targetWidth = 540
        val scale = targetWidth.toDouble() / screenWidth
        val h = (screenHeight * scale).toInt().coerceAtLeast(320)
        return Media(targetWidth, h, 45, fps.coerceIn(1, MAX_FPS))
    }

    /** Длинная сторона кадра при съёмке: не даём случайно попросить гиганта. */
    fun shotSide(maxSide: Int): Int = maxSide.coerceIn(320, 1920)

    /** Качество JPEG при съёмке: ниже 20 — каша, выше 95 — лишний вес. */
    fun shotQuality(quality: Int): Int = quality.coerceIn(20, 95)

    /** Сколько миллисекунд между кадрами. */
    fun frameInterval(fps: Int): Long = 1000L / fps.coerceIn(1, MAX_FPS)

    /** Кадр слишком большой для отправки? */
    fun frameTooBig(bytes: Int): Boolean = bytes <= 0 || bytes > MAX_FRAME_BYTES

    /** Размер куска голоса в байтах. */
    fun audioChunkBytes(ms: Int = AUDIO_CHUNK_MS): Int =
        SAMPLE_RATE * CHANNEL_BYTES * ms / 1000

    /** Сколько длится кусок голоса, если пришло столько байт. */
    fun audioChunkMs(bytes: Int): Int =
        if (bytes <= 0) 0 else bytes * 1000 / (SAMPLE_RATE * CHANNEL_BYTES)

    /** Пора ли отправить следующий кадр. */
    fun frameDue(now: Long, lastAt: Long, fps: Int): Boolean =
        now - lastAt >= frameInterval(fps)

    /** Ждать ли ещё ответа на вызов. */
    fun ringing(now: Long, startedAt: Long): Boolean = now - startedAt in 0..RING_MS

    /** Можно ли принимать вызов (мы не заняты). */
    fun canAccept(state: State): Boolean = state == State.IDLE || state == State.RINGING

    /** Наше состояние по входящему: раньше не было — звоним другому. */
    fun onInvite(current: State): State = if (current == State.IDLE) State.RINGING else current

    /** Что происходит после согласия. */
    fun onAccept(): State = State.ACTIVE

    // ------------------------------------------------------------------ речь

    fun inviteSpeech(name: String): String =
        "Созываю «$name»: экран и голос через сеть Джарвисов, сэр."

    fun incomingSpeech(name: String): String =
        "Сэр, созвон от «$name»: он показывает экран. Ответить?"

    fun connectedSpeech(name: String): String =
        "На связи с «$name», сэр. Вижу его экран."

    fun endedSpeech(name: String): String =
        "Созвон с «$name» завершён, сэр."

    fun declinedSpeech(name: String): String =
        "«$name» отклонил созвон, сэр."

    fun busySpeech(): String =
        "Уже идёт другой созвон, сэр."

    fun noScreenSpeech(): String =
        "Без разрешения на снимок экрана показать его не смогу, сэр. " +
            "Разрешение спрашивает система — один раз на созвон."

    fun offlineSpeech(name: String): String =
        "«$name» не в сети, сэр. Созвон возможен, когда оба узла на связи."

    /** Строка состояния для карточки созвона. */
    fun statusLine(state: State, name: String, muted: Boolean): String = when (state) {
        State.IDLE -> "Созвон завершён"
        State.CALLING -> "Созываю «$name»…"
        State.RINGING -> "Созвон от «$name». Ответить?"
        State.ACTIVE -> if (muted) {
            "На связи с «$name» · микрофон выключен"
        } else {
            "На связи с «$name» · говорю и показываю экран"
        }
    }
}
