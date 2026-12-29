package kz.jarvis.app

/**
 * Сколько сообщений из сети Джарвис объявляет голосом.
 *
 * Раньше он читал всё подряд: после перезапуска второй телефон присылал
 * очередь сообщений, и Джарвис зачитывал её как журнал — «v2424 передаёт
 * голосовое сообщение», и так по всему списку. Теперь голосом идёт только
 * свежее и не чаще, чем раз в несколько секунд; остальное — в уведомление и
 * в «Сообщения», без озвучки.
 *
 * Чистая логика, без Android: поэтому в scripts/test-logic.sh и с тестами.
 */
object NetSpeech {

    /** Не чаще одного объявления в столько миллисекунд. */
    const val MIN_GAP_MS = 4_000L

    /** Окно, внутри которого считаем количество объявлений. */
    const val WINDOW_MS = 60_000L

    /** Сколько сообщений за окно ещё озвучиваем. Дальше — молча. */
    const val MAX_IN_WINDOW = 3

    /** Повтор того же текста от того же устройства считаем старым. */
    const val DUPLICATE_MS = 10 * 60_000L

    /** Что делать с очередным входящим. */
    data class Decision(val speak: Boolean, val reason: String)

    /**
     * Объявлять ли сообщение голосом.
     *
     * @param now        текущее время
     * @param spokenAt   когда говорили последние сообщения (по возрастанию)
     * @param duplicate  такой же текст от того же устройства уже был
     */
    fun decide(now: Long, spokenAt: List<Long>, duplicate: Boolean): Decision {
        if (duplicate) return Decision(false, "повтор")
        val fresh = spokenAt.filter { it <= now }
        val last = fresh.maxOrNull()
        if (last != null && now - last < MIN_GAP_MS) return Decision(false, "слишком часто")
        val inWindow = fresh.count { now - it <= WINDOW_MS }
        if (inWindow >= MAX_IN_WINDOW) return Decision(false, "много за раз")
        return Decision(true, "")
    }

    /** Короткая строка для журнала: виды повторов и пачек. */
    fun heldSpeech(count: Int): String =
        if (count <= 0) "" else "Ещё $count из сети — в «Сообщениях», сэр."
}
