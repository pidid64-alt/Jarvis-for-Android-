package kz.jarvis.app

/**
 * Чистая политика энергопотребления Джарвиса.
 *
 * Самый дорогой узел — постоянный SpeechRecognizer с открытым микрофоном;
 * второй — активный Wi‑Fi scan. Политика не выключает функции, а задаёт паузы
 * между сессиями распознавания и экспоненциальную задержку повторных сканов.
 */
object Energy {

    enum class Mode(val id: Int, val title: String, val hint: String) {
        RESPONSIVE(
            0,
            "Максимальная отзывчивость",
            "Почти без пауз: Джарвис слышит быстрее, но микрофон и Wi‑Fi расходуют больше заряда."
        ),
        BALANCED(
            1,
            "Сбалансированный",
            "Рекомендуется. При погашенном экране делает короткие паузы между сессиями, а Wi‑Fi ищет всё реже, если рядом ничего нет."
        ),
        SAVER(
            2,
            "Экономный",
            "Самый низкий расход. С выключенным экраном пауза микрофона до 6 секунд — иногда слово «Джарвис» потребуется повторить."
        );

        companion object {
            val DEFAULT = BALANCED
            fun byId(id: Int): Mode = values().firstOrNull { it.id == id } ?: DEFAULT
        }
    }

    /**
     * Насколько сильно Джарвис жертвует зарядом ради того, чтобы услышать
     * «Джарвис» с первого раза и без задержки.
     */
    enum class Sensitivity(val id: Int, val title: String, val hint: String) {
        ECONOMY(
            0,
            "Беречь батарею",
            "Паузы между сессиями длиннее: если говорите издалека, слово «Джарвис» иногда придётся повторить."
        ),
        BALANCED(
            1,
            "Баланс",
            "Рекомендуется. Пауза короткая, а после того как вы уже позвали Джарвиса (10 минут), микрофон почти не закрывается."
        ),
        ALWAYS(
            2,
            "Всегда начеку",
            "Микрофон почти не закрывается и распознаватель получает больше гипотез: лучше слышит издалека, расход выше. Для зарядки или розетки."
        );

        companion object {
            val DEFAULT = BALANCED
            fun byId(id: Int): Sensitivity = values().firstOrNull { it.id == id } ?: DEFAULT
        }
    }

    /** Сколько времени после удачного вызова Джарвис слушает «начеку». */
    const val RECENT_WAKE_MS = 10 * 60_000L

    /**
     * Пауза после пустой сессии распознавания. Во время зарядки у обычных
     * режимов пауз почти нет; системное энергосбережение усиливает экономию.
     */
    fun wakeRestartDelayMs(
        mode: Mode,
        interactive: Boolean,
        charging: Boolean,
        systemPowerSave: Boolean,
        idle: Boolean = false,
        batteryLevel: Int = 100,
        sensitivity: Sensitivity = Sensitivity.BALANCED,
        recentWake: Boolean = false
    ): Long {
        if (charging && mode != Mode.SAVER) return 150L
        // Doze: система всё равно душит микрофон и сеть, поэтому не дёргаемся
        // каждые пару секунд — иначе телефон тратит заряд на борьбу с Doze.
        if (idle) {
            val base = when (mode) {
                Mode.RESPONSIVE -> 2_000L
                Mode.BALANCED -> 30_000L
                Mode.SAVER -> 60_000L
            }
            return adjustWakeDelay(base, mode, sensitivity, recentWake, charging = false, idle = true)
        }
        val low = batteryLevel in 0..15
        val base = when (mode) {
            Mode.RESPONSIVE -> if (systemPowerSave && !interactive) 750L else 150L
            Mode.BALANCED -> when {
                systemPowerSave && !interactive -> 5_000L
                interactive -> 300L
                low -> 4_000L
                else -> 2_500L
            }
            Mode.SAVER -> when {
                charging -> 750L
                systemPowerSave && !interactive -> 10_000L
                interactive -> 1_200L
                low -> 10_000L
                else -> 6_000L
            }
        }
        return adjustWakeDelay(base, mode, sensitivity, recentWake, charging)
    }

    /**
     * Чувствительность правит базовую паузу, но не ломает режим батареи.
     *
     * Логика: «Всегда начеку» сокращает паузу до 900 мс (и до 250 мс сразу
     * после вызова — человек ещё рядом и, скорее всего, говорит), «Беречь
     * батарею» удлиняет её до 3 секунд, а «Баланс» остаётся как есть, но после
     * удачного вызова тоже слушает почти без пауз.
     */
    fun adjustWakeDelay(
        base: Long,
        mode: Mode,
        sensitivity: Sensitivity = Sensitivity.BALANCED,
        recentWake: Boolean = false,
        charging: Boolean = false,
        idle: Boolean = false
    ): Long {
        // на зарядке экономить нечего
        if (charging && mode != Mode.SAVER) return base
        // В Doze микрофон душит система: сокращаем паузу только пока человек
        // рядом (после вызова), и только до пяти секунд.
        if (idle) {
            return if (recentWake && sensitivity != Sensitivity.ECONOMY) {
                base.coerceAtMost(5_000L)
            } else {
                base
            }
        }
        val fast = recentWake
        val out = when (sensitivity) {
            // режим «максимальная отзывчивость» уже выбран осознанно
            Sensitivity.ECONOMY -> if (mode == Mode.RESPONSIVE) base else maxOf(base, 3_000L)
            Sensitivity.BALANCED -> if (fast) minOf(base, 500L) else base
            Sensitivity.ALWAYS -> if (fast) minOf(base, 250L) else minOf(base, 900L)
        }
        return out.coerceAtLeast(150L)
    }

    /** Как часто проверять «не умер ли распознаватель» — тоже за счёт батареи. */
    fun watchdogMs(
        mode: Mode,
        interactive: Boolean,
        charging: Boolean,
        sensitivity: Sensitivity = Sensitivity.BALANCED
    ): Long = when {
        charging -> 12_000L
        interactive -> 12_000L
        sensitivity == Sensitivity.ALWAYS -> 12_000L
        mode == Mode.RESPONSIVE -> 15_000L
        mode == Mode.BALANCED -> 30_000L
        else -> 45_000L
    }

    /**
     * Задержка следующего активного Wi‑Fi-скана после того, как открытых сетей
     * не оказалось. [emptyScans] начинается с 1. Ограничение сверху не даёт
     * службе исчезнуть навсегда; включение экрана всё равно запускает проверку.
     */
    fun wifiEmptyRetryMs(mode: Mode, emptyScans: Int, systemPowerSave: Boolean): Long {
        val n = emptyScans.coerceAtLeast(1)
        val minutes = when (mode) {
            Mode.RESPONSIVE -> when (n) {
                1 -> 2
                2 -> 4
                3 -> 8
                else -> 15
            }
            Mode.BALANCED -> when (n) {
                1 -> 5
                2 -> 10
                3 -> 20
                else -> 30
            }
            Mode.SAVER -> when (n) {
                1 -> 10
                2 -> 20
                3 -> 40
                else -> 60
            }
        }
        val adjusted = if (systemPowerSave) {
            maxOf(minutes, when (mode) {
                Mode.RESPONSIVE -> 10
                Mode.BALANCED -> 30
                Mode.SAVER -> 60
            })
        } else minutes
        return adjusted * 60_000L
    }

    /** После найденной сети Android получает время подключиться без новых scan. */
    fun wifiFoundRetryMs(mode: Mode, systemPowerSave: Boolean): Long {
        val minutes = when (mode) {
            Mode.RESPONSIVE -> 5
            Mode.BALANCED -> 15
            Mode.SAVER -> 30
        }
        return maxOf(minutes, if (systemPowerSave) 30 else 0) * 60_000L
    }
}
