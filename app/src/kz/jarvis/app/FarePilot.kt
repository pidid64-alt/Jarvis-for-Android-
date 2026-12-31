package kz.jarvis.app

import java.util.Locale

/**
 * «Джарвис, оплати проезд» — доводим дело до кнопки.
 *
 * Человек хочет нажать ОДНУ кнопку — подтверждение платежа. Всё остальное
 * (открыть Avtobys, зайти в «Оплата», выбрать «Номер», вписать пять цифр)
 * делает [FarePilotService] через службу специальных возможностей Android:
 * другого законного способа нажимать кнопки в чужом приложении нет.
 *
 * Здесь — только чистая логика: что делать на очередном экране и что нельзя
 * нажимать никогда. Поэтому файл в scripts/test-logic.sh и покрыт тестами.
 *
 * ЖЕЛЕЗНОЕ ПРАВИЛО: кнопки, которые двигают деньги («Оплатить»,
 * «Подтвердить», «Списать», «Купить», «Перевести»), не нажимаются ни при
 * каких условиях. Подтверждение платежа — всегда человек.
 */
object FarePilot {

    /** Что делать на текущем экране. */
    enum class Step { WAIT, OPEN_PAYMENT, OPEN_NUMBER, FILL, DONE }

    /**
     * Стадия сессии. Раньше решение принималось по одному снимку экрана, и
     * это давало залипание: на экране сканера видно «Отсканируйте QR-код», а
     * кнопку «Номер» служба не находила — план снова говорил «нажми
     * «Оплату»», и Джарвис крутил одну и ту же синюю кнопку.
     * Теперь стадия двигается только вперёд.
     */
    enum class Stage { FIND_PAYMENT, FIND_NUMBER, FILL, DONE }

    /** Экран глазами службы: тексты видимых узлов и наличие поля ввода. */
    data class Screen(
        val texts: List<String>,
        val hasEditable: Boolean,
        /** В поле ввода уже стоит наш номер. */
        val fieldHasCode: Boolean = false
    )

    // ---------------------------------------------------------------- сессия

    /**
     * Идёт ли сейчас сессия. Пока false, служба не читает экран вообще:
     * вне команды «оплати проезд» она слепая.
     */
    @Volatile
    var active: Boolean = false
        private set

    /** Пакет приложения оплаты, в котором работаем. */
    @Volatile
    var targetPackage: String = ""
        private set

    /** Номер текущей сессии и последний вписанный — только цифры. */
    @Volatile
    var code: String = ""
        private set

    @Volatile
    var lastCode: String = ""
        private set

    /** Номер сессии: по нему [FarePilotRunner] понимает, что началась новая. */
    @Volatile
    var session: Int = 0
        private set

    /** Начать сессию: дальше служба сама дойдёт до поля ввода. */
    fun start(pkg: String, value: String) {
        session++
        targetPackage = pkg
        code = value
        lastCode = value
        active = true
    }

    /** Закончить сессию — экран снова не читаем. */
    fun stop() {
        active = false
    }

    /** Пределы сессии: чтобы служба не «кликала по кругу» бесконечно. */
    const val MAX_ACTIONS = 12
    const val MAX_MS = 90_000L

    /** Сколько ждать между действиями: интерфейс не любит очередей. */
    const val STEP_DELAY_MS = 700L

    fun norm(raw: String?): String =
        raw.orEmpty().trim().lowercase(Locale.ROOT).replace('ё', 'е')
            .replace(Regex("\\s+"), " ")

    /**
     * Денежные кнопки. «Оплата» (вкладка) — можно, «Оплатить» — никогда.
     */
    fun isForbidden(raw: String?): Boolean {
        val t = norm(raw)
        if (t.isEmpty()) return false
        if (t == "оплата") return false
        if (t.startsWith("оплат")) return true
        return t.contains("подтверд") || t.contains("спис") ||
            t.contains("куп") || t.contains("перевест")
    }

    /**
     * Похоже ли подпись на цель.
     *
     * Строгое равенство слишком хрупкое: у кнопки бывает подпись «Номер»,
     * «123 Номер», «Номер ▸» — всё это одна и та же кнопка. Но длинные
     * фразы («Оплата проезда», «Введите номер …») не принимаем: там легко
     * нажать не то.
     */
    fun matches(text: String?, target: String): Boolean {
        val t = norm(text)
        val g = norm(target)
        if (t.isEmpty() || g.isEmpty()) return false
        if (t == g) return true
        if (t.length > g.length + 6) return false
        return t.startsWith(g) || t.endsWith(" $g") || t.contains(" $g ") ||
            t.contains(g) && !t.contains(" ")
    }

    /** Нажимать ли этот узел: подпись похожа на цель и не денежная. */
    fun canClick(text: String?, target: String): Boolean {
        if (!matches(text, target)) return false
        return !isForbidden(text)
    }

    /**
     * План на экран.
     *
     * Порядок важен: сначала смотрим, не заполнено ли уже поле; потом —
     * есть ли поле ввода; потом ищем кнопку «Номер» (экран сканера QR), и
     * только затем нижнюю вкладку «Оплата» (главный экран).
     */
    fun plan(s: Screen): Step = plan(Stage.FIND_PAYMENT, s)

    /** План с учётом стадии: назад не откатываемся. */
    fun plan(stage: Stage, s: Screen): Step {
        val hasNumberChip = s.texts.any { canClick(it, "Номер") }
        val hasPaymentTab = s.texts.any { canClick(it, "Оплата") }
        val hasQr = s.texts.any {
            val t = norm(it)
            t == "qr" || t.contains("qr-код") || t.contains("отсканируйте")
        }
        return when (stage) {
            Stage.DONE -> Step.DONE
            Stage.FIND_PAYMENT -> when {
                s.fieldHasCode -> Step.DONE
                s.hasEditable -> Step.FILL
                hasNumberChip -> Step.OPEN_NUMBER
                hasPaymentTab || hasQr -> Step.OPEN_PAYMENT
                else -> Step.WAIT
            }
            Stage.FIND_NUMBER -> when {
                s.fieldHasCode -> Step.DONE
                s.hasEditable -> Step.FILL
                hasNumberChip -> Step.OPEN_NUMBER
                else -> Step.WAIT
            }
            Stage.FILL -> when {
                s.fieldHasCode -> Step.DONE
                s.hasEditable -> Step.FILL
                // Экран вернулся к выбору: значит «Номер» не нажался (или лист
                // закрылся) — жмём ещё раз, а не ждём в тишине.
                hasNumberChip -> Step.OPEN_NUMBER
                else -> Step.WAIT
            }
        }
    }

    /** Куда двигаться после удачного действия. */
    fun after(step: Step): Stage = when (step) {
        Step.OPEN_PAYMENT -> Stage.FIND_NUMBER
        Step.OPEN_NUMBER -> Stage.FILL
        Step.FILL -> Stage.DONE
        Step.DONE -> Stage.DONE
        Step.WAIT -> Stage.FIND_PAYMENT
    }

    /**
     * Подпись похожа на кнопку «Номер», даже если это не точное слово.
     *
     * Нужна как второй заход: в живых приложениях подпись бывает «Номер
     * билета», «123 Номер», «Номер ▸». Длинные подсказки («Введите номер с
     * наклейки в салоне…») и денежные фразы сюда не попадают.
     */
    fun looksLikeNumberLabel(raw: String?): Boolean {
        val t = norm(raw)
        if (t.isEmpty() || t.length > 24) return false
        if (!t.contains("номер")) return false
        return !isForbidden(t)
    }

    /** Подписи соседних кнопок того же экрана — по ним ищем «Номер» вслепую. */
    fun chipAnchor(raw: String?): String? {
        return when (norm(raw)) {
            "qr", "qr-код", "qr код" -> "QR"
            "bluetooth", "блютуз" -> "Bluetooth"
            "nfc", "нфс" -> "NFC"
            else -> null
        }
    }

    /** Индекс первого разрешённого совпадения — для нажатия. */
    fun indexOf(texts: List<String>, target: String): Int? {
        for ((i, text) in texts.withIndex()) {
            if (canClick(text, target)) return i
        }
        return null
    }

    /**
     * Куда касаться внутри кнопки, по порядку попыток.
     *
     * Первая попытка — центр. Дальше — четверти: кнопка бывает перекрыта
     * прозрачной подложкой или «съеденной» краем листа, и центр не всегда
     * попадает в живое место. Все точки внутри прямоугольника самой кнопки,
     * поэтому попасть в чужую (тем более денежную) невозможно.
     */
    fun touchPoints(left: Int, top: Int, right: Int, bottom: Int): List<Pair<Int, Int>> {
        if (right <= left || bottom <= top) return emptyList()
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        val w = right - left
        val h = bottom - top
        return listOf(
            cx to cy,
            left + w / 4 to cy,
            right - w / 4 to cy,
            cx to top + h / 4,
            cx to bottom - h / 4
        )
    }

    /** Сколько попыток касания делаем, прежде чем признать, что кнопка не жмётся. */
    const val MAX_TOUCH_TRIES = 3

    /** Не пора ли остановиться. */
    fun withinLimits(actions: Int, elapsedMs: Long): Boolean =
        actions < MAX_ACTIONS && elapsedMs in 0..MAX_MS

    /**
     * В поле уже наш номер? Сравниваем только цифры: клавиатура и маска могут
     * вставить пробелы или дефисы.
     */
    fun fieldHolds(fieldText: String?, code: String): Boolean {
        val have = fieldText.orEmpty().filter { it.isDigit() }
        val want = code.filter { it.isDigit() }
        return want.isNotEmpty() && have == want
    }

    /** Что сказать человеку, когда номер вписан. */
    fun filledSpeech(code: String): String =
        "Номер — ${Fare.spoken(code)} — вписал в Avtobys, сэр. Осталась одна " +
            "кнопка: подтверждение платежа. Её нажимаете вы."

    /** Что сказать, если автозаполнение не получилось. */
    fun failedSpeech(reason: String = ""): String {
        val why = when {
            reason.isBlank() -> ""
            reason == "нет окон" ->
                " Окно Avtobys мне не видно — проверьте, что служба «Джарвис — " +
                    "автоотправка» включена и Avtobys открылся."
            reason == "нет кнопки" ->
                " Кнопку «Номер» на экране не нашёл — она могла быть ниже, " +
                    "попробуйте ещё раз, я подтяну лист."
            else -> " Причина: $reason."
        }
        return "Не смог сам вписать номер, сэр.$why Он в буфере обмена: в Avtobys " +
            "«Оплата» → «Номер» → вставьте."
    }

    // -------------------------------------------------- вкладки вслепую

    /** У Avtobys пять вкладок снизу: Avtobys, Маршруты, Оплата, Уведомления, Профиль. */
    const val BOTTOM_TABS = 5

    /** «Оплата» — третья из пяти, то есть ровно по центру экрана. */
    const val PAYMENT_TAB_INDEX = 2

    /** X центра вкладки по ширине экрана: для «Оплаты» это середина. */
    fun bottomTabX(width: Int, index: Int = PAYMENT_TAB_INDEX, tabs: Int = BOTTOM_TABS): Int {
        if (width <= 0 || tabs <= 0) return width / 2
        val i = index.coerceIn(0, tabs - 1)
        return width * (2 * i + 1) / (2 * tabs)
    }

    /**
     * Порядок карточек сетки оплаты по экрану: сверху вниз, слева направо.
     *
     * Нужен, когда подписей в дереве нет и остаётся геометрия: четыре
     * карточки в две строки — «QR» и «Bluetooth» сверху, «NFC» и «Номер»
     * снизу, значит [3] — искомая «Номер».
     */
    fun gridOrder(centers: List<Pair<Int, Int>>, screenHeight: Int): List<Pair<Int, Int>> {
        val row = if (screenHeight > 0) (screenHeight / 8).coerceAtLeast(1) else 1
        return centers.sortedWith(compareBy({ it.second / row }, { it.first }))
    }

    /**
     * Пора ли нажать нижнюю вкладку «Оплата» вслепую.
     *
     * Нужно, когда вкладки отрисованы картинками: текста «Оплата» в дереве
     * нет, кнопок «QR/Bluetooth/NFC/Номер» тоже, и служба просто стоит.
     * Ждём 2,5 секунды — интерфейс успевает отрисоваться — и жмём центр
     * нижней панели: вкладки деньги не двигают, поэтому это безопасно.
     */
    fun blindPaymentTab(seen: List<String>, elapsedMs: Long): Boolean {
        if (elapsedMs < 2500) return false
        val hasPayment = seen.any { canClick(it, "Оплата") }
        val hasNumber = seen.any { canClick(it, "Номер") || looksLikeNumberLabel(it) }
        val hasAnchor = seen.any { chipAnchor(it) != null }
        return !hasPayment && !hasNumber && !hasAnchor
    }
}
