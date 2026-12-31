package kz.jarvis.app

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Руки Джарвиса в приложении оплаты.
 *
 * Живёт внутри уже существующей службы специальных возможностей
 * ([AutoSendService]) — второй такой службы не нужно, человек включает одну
 * галочку. Работает только по команде «оплати проезд» и только в окне
 * приложения оплаты:
 *
 *   1. экран «Оплата» — нажимаем «Оплата» (нижняя вкладка);
 *   2. экран со сканером — нажимаем «Номер»;
 *   3. появилось поле ввода — вписываем пять цифр через ACTION_SET_TEXT;
 *   4. говорим «осталась одна кнопка» и уходим.
 *
 * Кнопки, которые двигают деньги, не нажимаются никогда
 * ([FarePilot.isForbidden]); подтверждение платежа — всегда человек.
 */
object FarePilotRunner {

    private var seenSession = -1
    private var actions = 0
    private var startedAt = 0L
    private var lastActionAt = 0L
    private var finished = false
    private var nextAt = 0L

    /** Стадия сессии: только вперёд — так синяя кнопка не жмётся по кругу. */
    private var stage = FarePilot.Stage.FIND_PAYMENT

    /** Что уже нажимали в этой сессии: второй раз то же самое не жмём. */
    private val clicked = HashMap<String, Int>()

    private var stageAt = 0L
    private var swipes = 0

    /** Почему не вышло — эту причину слышит человек. */
    private var reason = ""

    /** Прямоугольник найденной кнопки «Номер» и признак повторного касания. */
    private var numberRect: android.graphics.Rect? = null
    private var numberGestureRetried = false

    /** Сетку из четырёх кнопок пробуем один раз за сессию. */
    private var chipGridTapped = false

    /** Сколько раз пробовали вписать номер в поле. */
    private var fillTries = 0

    /**
     * Свой такт из службы (раз в 400 мс), независимо от событий Android:
     * на «нарисованных» экранах событий после нажатия может не быть вовсе.
     */
    fun tick(service: AccessibilityService) {
        if (!FarePilot.active) return
        if (FarePilot.session != seenSession) {
            // новая сессия стартует и без события смены окна
            try {
                onEvent(service, FarePilot.targetPackage)
            } catch (e: Throwable) { }
            return
        }
        try {
            onEvent(service, FarePilot.targetPackage)
        } catch (e: Throwable) { }
    }

    /** Точка входа: вызывается из службы на каждое событие нужного окна. */
    fun onEvent(service: AccessibilityService, pkg: String) {
        if (!FarePilot.active) return
        if (pkg != FarePilot.targetPackage) return
        if (FarePilot.session != seenSession) {
            seenSession = FarePilot.session
            actions = 0
            startedAt = 0L
            lastActionAt = 0L
            nextAt = 0L
            finished = false
            stage = FarePilot.Stage.FIND_PAYMENT
            stageAt = 0L
            swipes = 0
            reason = ""
            numberRect = null
            numberGestureRetried = false
            chipGridTapped = false
            fillTries = 0
            clicked.clear()
            log(service, "начал: пакет $pkg, номер ${FarePilot.code}")
        }
        if (finished) return
        val now = SystemClock.elapsedRealtime()
        if (now < nextAt) return
        if (startedAt == 0L) startedAt = now
        if (!FarePilot.withinLimits(actions, now - startedAt)) {
            finish(service, false)
            return
        }
        try {
            step(service)
        } catch (e: Throwable) {
            // одно странное окно не должно ломать ни оплату, ни остальное
            retry(service)
        }
    }

    private fun step(service: AccessibilityService) {
        // Смотрим ВСЕ окна приложения оплаты, а не только активное: сканер QR
        // и нижние листы часто живут в отдельном окне, и в активном дереве
        // нужной кнопки просто нет.
        val nodes = ArrayList<AccessibilityNodeInfo>()
        try {
            val seen = HashSet<AccessibilityNodeInfo>()
            for (root in rootsOf(service)) {
                if (!seen.add(root)) continue
                walk(root, nodes, 0)
            }
            if (nodes.isEmpty()) {
                reason = "нет окон"
                logEmpty(service)
                retry(service)
                return
            }
            act(service, nodes)
        } finally {
            // Каждый узел держит ссылку на живое окно. Если их не отпускать,
            // четыре раза в секунду копится память — из-за этого графический
            // интерфейс и перезагружался.
            for (n in nodes) {
                try { n.recycle() } catch (e: Throwable) { }
            }
        }
    }

    /** Один шаг по уже собранному дереву экрана. */
    private fun act(service: AccessibilityService, nodes: List<AccessibilityNodeInfo>) {

        val code = FarePilot.code
        val texts = ArrayList<String>(nodes.size)
        for (n in nodes) {
            try {
                n.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
                n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            } catch (e: Throwable) { }
        }
        val field = nodes.firstOrNull { isEditable(it) }
        val fieldText = try { field?.text?.toString() } catch (e: Throwable) { null }
        val screen = FarePilot.Screen(
            texts = texts,
            hasEditable = field != null,
            fieldHasCode = field != null && FarePilot.fieldHolds(fieldText, code)
        )

        val step = FarePilot.plan(stage, screen)
        if (stageAt == 0L) stageAt = SystemClock.elapsedRealtime()

        when (step) {
            FarePilot.Step.DONE -> finish(service, true)
            FarePilot.Step.FILL -> {
                if (field != null && fillField(service, field, code)) {
                    log(service, "вписал номер в поле")
                    stage = FarePilot.Stage.DONE
                    finish(service, true)
                } else {
                    fillTries++
                    log(
                        service,
                        "поле есть, но записать не вышло (попытка $fillTries), " +
                            "в поле: \"${fieldText?.take(12)}\", hint: \"${hintOf(field)}\""
                    )
                    if (fillTries >= 4) {
                        reason = "поле не приняло номер"
                        finish(service, false)
                    } else {
                        nextAt = SystemClock.elapsedRealtime() + FarePilot.STEP_DELAY_MS
                    }
                }
            }
            FarePilot.Step.OPEN_NUMBER -> {
                if (!clickByText(service, nodes, "Номер")) {
                    // Подписи «Номер» в дереве нет (custom-отрисовка, Compose,
                    // иконка без текста). Тогда жмём по расположению: кнопка
                    // «Номер» стоит справа от «NFC», на одной строке с ней.
                    tapNumberByLayout(service, nodes)
                }
            }
            FarePilot.Step.OPEN_PAYMENT -> clickByText(service, nodes, "Оплата")
            FarePilot.Step.WAIT -> {
                val waited = SystemClock.elapsedRealtime() - stageAt
                val permission = permissionDialog(service)
                if (permission) {
                    // Avtobys просит разрешение на камеру для своего сканера:
                    // системное окно чужое, нажать за человека нельзя
                    log(service, "мешает системный запрос разрешения")
                    say(service, "Avtobys просит разрешение — разрешите один раз, и повторите «оплати проезд».")
                    finish(service, false)
                } else if (stage == FarePilot.Stage.FIND_PAYMENT &&
                    clicked["вкладка"] == null &&
                    FarePilot.blindPaymentTab(texts, waited) &&
                    isForeground(service)
                ) {
                    // Вкладки нарисованы картинками: текста «Оплата» в дереве
                    // нет. «Оплата» — третья из пяти вкладок, то есть центр
                    // нижней панели. Вкладки деньги не двигают.
                    val metrics = service.resources.displayMetrics
                    val x = FarePilot.bottomTabX(metrics.widthPixels)
                    val y = (metrics.heightPixels * 0.955f).toInt()
                    log(service, "текста «Оплата» нет — жму центр нижней панели ($x, $y)")
                    if (tap(service, x, y)) {
                        clicked["вкладка"] = 1
                        actions++
                        stage = FarePilot.Stage.FIND_NUMBER
                        stageAt = SystemClock.elapsedRealtime()
                        nextAt = stageAt + FarePilot.STEP_DELAY_MS * 2
                    } else {
                        reason = "нет кнопки"
                        retry(service)
                    }
                } else if (stage == FarePilot.Stage.FILL && numberRect != null &&
                    waited > 1_500
                ) {
                    // «Номер» нажали, а поля нет: жмём ещё раз настоящим
                    // касанием — соседней точкой той же кнопки.
                    repeatNumberTouch(service)
                } else if (stage == FarePilot.Stage.FIND_NUMBER && waited > 1_800 &&
                    !chipGridTapped
                ) {
                    // Текста «Номер» в дереве нет и соседних подписей тоже:
                    // считаем сетку из четырёх кнопок по их прямоугольникам и
                    // жмём четвёртую — это «Номер» (QR и Bluetooth сверху,
                    // NFC и Номер снизу).
                    chipGridTapped = true
                    tapChipGridByLayout(service, nodes)
                } else if (stage == FarePilot.Stage.FIND_NUMBER && hasChipAnchors(nodes)) {
                    // «Номер» в дереве нет, но соседние кнопки видны — жмём по месту
                    tapNumberByLayout(service, nodes)
                } else if (stage == FarePilot.Stage.FIND_NUMBER && waited > 2_000 && swipes < 2) {
                    swipes++
                    log(service, "не вижу «Номер», подтягиваю лист вверх")
                    swipeUp(service)
                    stageAt = SystemClock.elapsedRealtime()
                    nextAt = stageAt + FarePilot.STEP_DELAY_MS * 2
                } else {
                    logSeen(service, texts, "жду")
                    retry(service)
                }
            }
        }
    }

    /** На переднем плане приложение оплаты? */
    private fun isForeground(service: AccessibilityService): Boolean = try {
        val root = service.rootInActiveWindow
        root?.packageName?.toString() == FarePilot.targetPackage
    } catch (e: Throwable) {
        false
    }

    private var lastEmptyLog = 0L

    /** Диагностика: окон приложения оплаты не видно вообще (служба, фокус, заставка). */
    private fun logEmpty(service: AccessibilityService) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastEmptyLog < 3_000) return
        lastEmptyLog = now
        val windows = try {
            service.windows.joinToString(", ") { w ->
                val pkg = try { w.root?.packageName?.toString() } catch (e: Throwable) { "?" }
                try {
                    val b = android.graphics.Rect()
                    w.root?.getBoundsInScreen(b)
                    "$pkg ${b.width()}x${b.height()}"
                } catch (e: Throwable) {
                    pkg ?: "?"
                }
            }
        } catch (e: Throwable) {
            "нет доступа к windows: ${e.message?.take(40)}"
        }
        log(
            service,
            "не вижу окон ${FarePilot.targetPackage} (окон всего: ${windows.ifBlank { "ноль" }}), " +
                "стадия $stage"
        )
    }

    /** Видны ли соседние кнопки «QR» / «Bluetooth» / «NFC». */
    private fun hasChipAnchors(nodes: List<AccessibilityNodeInfo>): Boolean {
        for (n in nodes) {
            val text = try { n.text?.toString() } catch (e: Throwable) { null }
            val desc = try { n.contentDescription?.toString() } catch (e: Throwable) { null }
            if (FarePilot.chipAnchor(text) != null || FarePilot.chipAnchor(desc) != null) return true
        }
        return false
    }

    /** Висит ли системный запрос разрешения (камера у Avtobys). */
    private fun permissionDialog(service: AccessibilityService): Boolean = try {
        service.windows.any { w ->
            val pkg = try { w.root?.packageName?.toString() } catch (e: Throwable) { null }
            pkg != null && (pkg.contains("permissioncontroller") || pkg.contains("packageinstaller"))
        }
    } catch (e: Throwable) {
        false
    }

    private fun say(service: AccessibilityService, text: String) {
        try {
            if (Prefs.ttsOn(service)) Speaker.once(service.applicationContext, text)
        } catch (e: Throwable) { }
    }

    /** Корни всех окон, которые сейчас принадлежат приложению оплаты. */
    private fun rootsOf(service: AccessibilityService): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(2)
        try {
            for (w in service.windows) {
                val root = try { w.root } catch (e: Throwable) { null } ?: continue
                val pkg = try { root.packageName?.toString() } catch (e: Throwable) { null }
                if (pkg == FarePilot.targetPackage) out.add(root)
            }
        } catch (e: Throwable) { }
        if (out.isEmpty()) {
            // Чужое окно не читаем и не жмём: только если на переднем плане
            // именно приложение оплаты (иначе такт службы мог бы нажать
            // что-нибудь в другом приложении).
            val active = try { service.rootInActiveWindow } catch (e: Throwable) { null }
            val pkg = try { active?.packageName?.toString() } catch (e: Throwable) { null }
            if (active != null && pkg == FarePilot.targetPackage) out.add(active)
        }
        return out
    }

    /** Диагностика: что служба реально видит на экране. */
    private fun logSeen(service: AccessibilityService, texts: List<String>, why: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLoggedAt < 1_500) return
        lastLoggedAt = now
        val sample = texts.asSequence()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(10)
            .joinToString(" | ") { it.take(28) }
        log(service, "стадия $stage, $why: $sample")
    }

    private var lastLoggedAt = 0L

    private fun log(service: AccessibilityService, line: String) {
        AutoLog.add(service, "оплата: $line")
    }

    /** Подтянуть нижний лист вверх — если нужная кнопка ниже экрана. */
    private fun swipeUp(service: AccessibilityService) {
        try {
            val metrics = service.resources.displayMetrics
            val x = metrics.widthPixels / 2f
            val path = android.graphics.Path().apply {
                moveTo(x, metrics.heightPixels * 0.78f)
                lineTo(x, metrics.heightPixels * 0.42f)
            }
            service.dispatchGesture(
                android.accessibilityservice.GestureDescription.Builder()
                    .addStroke(
                        android.accessibilityservice.GestureDescription.StrokeDescription(
                            path, 0, 320
                        )
                    )
                    .build(),
                null, null
            )
        } catch (e: Throwable) {
            log(service, "свайп не вышел: ${e.message?.take(40)}")
        }
    }

    /** Нажать узел с нужным текстом — и никогда денежный. */
    private fun clickByText(
        service: AccessibilityService,
        nodes: List<AccessibilityNodeInfo>,
        target: String
    ): Boolean {
        var found: AccessibilityNodeInfo? = null
        // 1) точное/почти точное совпадение
        for (n in nodes) {
            val text = try { n.text?.toString() } catch (e: Throwable) { null }
            val desc = try { n.contentDescription?.toString() } catch (e: Throwable) { null }
            if (FarePilot.canClick(text, target) || FarePilot.canClick(desc, target)) {
                found = n
                break
            }
        }
        // 2) «Номер билета», «123 Номер», «Номер ▸» — только для кнопки «Номер»
        if (found == null && target == "Номер") {
            for (n in nodes) {
                val text = try { n.text?.toString() } catch (e: Throwable) { null }
                val desc = try { n.contentDescription?.toString() } catch (e: Throwable) { null }
                if (FarePilot.looksLikeNumberLabel(text) || FarePilot.looksLikeNumberLabel(desc)) {
                    found = n
                    break
                }
            }
        }
        val node = found ?: return false
        // страховка уже по самому узлу: деньги не трогаем ни при каких условиях
        val label = try { node.text?.toString() ?: node.contentDescription?.toString() } catch (e: Throwable) { null }
        if (FarePilot.isForbidden(label)) {
            finish(service, false)
            return true
        }
        // одно и то же не жмём второй раз: именно так Джарвис крутил одну
        // синюю кнопку, когда не находил «Номер»
        val times = clicked[target] ?: 0
        if (times >= FarePilot.MAX_TOUCH_TRIES) {
            log(service, "«$target» нажимал $times раза — больше не жму")
            giveUp(service, "кнопка «$target» не отвечает")
            return true
        }
        if (target == "Номер") {
            val r = android.graphics.Rect()
            try {
                node.getBoundsInScreen(r)
            } catch (e: Throwable) { }
            if (r.width() > 0 && r.height() > 0) numberRect = r
        }
        // Настоящее касание, а не ACTION_CLICK: у нарисованных кнопок Avtobys
        // программное нажатие возвращает «получилось», но приложение его не
        // слышит — именно поэтому «Номер» не нажимался.
        val rect = android.graphics.Rect()
        try { node.getBoundsInScreen(rect) } catch (e: Throwable) { }
        if (target == "Номер" && rect.width() > 0 && rect.height() > 0) numberRect = rect
        val ok = if (rect.width() > 0 && rect.height() > 0) {
            touchInside(service, rect, times, target)
        } else {
            // границ нет — остаётся программное нажатие
            click(service, node)
        }
        if (ok) {
            // Считаем попытки, а не успех: если приложение не отреагировало,
            // следующий такт нажмёт соседнюю точку той же кнопки.
            clicked[target] = times + 1
            actions++
            lastActionAt = SystemClock.elapsedRealtime()
            stageAt = lastActionAt
            // Стадию вперёд не двигаем: её сдвинет план, когда на экране
            // действительно появится поле ввода. Иначе «Номер» считался
            // нажатым, хотя экран не изменился.
            if (target == "Оплата") stage = FarePilot.Stage.FIND_NUMBER
            nextAt = lastActionAt + FarePilot.STEP_DELAY_MS * 2
            log(
                service,
                "нажал «$target» касанием, попытка ${times + 1} " +
                    "(видел: ${label?.take(20)}), ${Hands.lastReport}"
            )
            return true
        }
        log(service, "«$target» не нажался: ${Hands.lastReport}")
        return false
    }

    /**
     * Касание внутри кнопки: точка зависит от номера попытки.
     *
     * Центр, затем четверти — всё внутри прямоугольника самой кнопки.
     */
    private fun touchInside(
        service: AccessibilityService,
        rect: android.graphics.Rect,
        attempt: Int,
        target: String
    ): Boolean {
        val pts = FarePilot.touchPoints(rect.left, rect.top, rect.right, rect.bottom)
        if (pts.isEmpty()) return false
        val p = pts[attempt % pts.size]
        log(
            service,
            "касание «$target» в (${p.first}, ${p.second}), попытка ${attempt + 1} " +
                "из ${FarePilot.MAX_TOUCH_TRIES}"
        )
        return tap(service, p.first, p.second)
    }

    /** Ещё одно касание «Номер», когда экран не отреагировал на первое. */
    private fun repeatNumberTouch(service: AccessibilityService) {
        val r = numberRect ?: return
        val times = clicked["Номер"] ?: 0
        if (times >= FarePilot.MAX_TOUCH_TRIES) {
            giveUp(service, "кнопка «Номер» не отвечает на касание")
            return
        }
        log(service, "экран не отреагировал на «Номер» — касаюсь соседней точки той же кнопки")
        if (touchInside(service, r, times, "Номер")) {
            clicked["Номер"] = times + 1
            actions++
            stageAt = SystemClock.elapsedRealtime()
            nextAt = stageAt + FarePilot.STEP_DELAY_MS * 2
        } else {
            retry(service)
        }
    }

    /**
     * Кнопка «Номер» по расположению.
     *
     * На экране «Оплата» четыре кнопки в две строки: «QR» и «Bluetooth» сверху,
     * «NFC» и «Номер» снизу. Если текста «Номер» в дереве нет, но видны
     * соседки — жмём точку справа от «NFC» (или снизу от «Bluetooth»).
     * Координаты берём из самих узлов, поэтому это работает при любом
     * разрешении и плотности экрана.
     */
    private fun tapNumberByLayout(service: AccessibilityService, nodes: List<AccessibilityNodeInfo>) {
        val tries = clicked["Номер"] ?: 0
        if (tries >= FarePilot.MAX_TOUCH_TRIES) {
            giveUp(service, "кнопка «Номер» не находится")
            return
        }
        var qr: android.graphics.Rect? = null
        var bt: android.graphics.Rect? = null
        var nfc: android.graphics.Rect? = null
        for (n in nodes) {
            val text = try { n.text?.toString() } catch (e: Throwable) { null }
            val desc = try { n.contentDescription?.toString() } catch (e: Throwable) { null }
            val anchor = FarePilot.chipAnchor(text) ?: FarePilot.chipAnchor(desc) ?: continue
            val rect = android.graphics.Rect()
            try {
                n.getBoundsInScreen(rect)
            } catch (e: Throwable) {
                continue
            }
            if (rect.width() <= 0 || rect.height() <= 0) continue
            when (anchor) {
                "QR" -> if (qr == null) qr = rect
                "Bluetooth" -> if (bt == null) bt = rect
                "NFC" -> if (nfc == null) nfc = rect
            }
        }

        val targetX: Int
        val targetY: Int
        when {
            nfc != null && bt != null -> {
                // «Номер» — справа от «NFC», на той же строке
                targetX = bt.centerX()
                targetY = nfc.centerY()
            }
            nfc != null -> {
                targetX = nfc.centerX() + nfc.width()
                targetY = nfc.centerY()
            }
            bt != null -> {
                targetX = bt.centerX()
                targetY = bt.centerY() + bt.height()
            }
            else -> {
                log(service, "соседние кнопки не видны: QR=$qr BT=$bt NFC=$nfc")
                retry(service)
                return
            }
        }
        // Попытки идут по точкам вокруг вычисленного центра: кнопка та же,
        // но промах по краю больше не значит «не нажимается».
        val pts = FarePilot.touchPoints(targetX - 60, targetY - 40, targetX + 60, targetY + 40)
        val p = pts.getOrNull(tries % (pts.size.coerceAtLeast(1)))
            ?: (targetX to targetY)
        log(
            service,
            "жму «Номер» по расположению: (${p.first}, ${p.second}), попытка ${tries + 1}, " +
                "qr=$qr bt=$bt nfc=$nfc"
        )
        if (tap(service, p.first, p.second)) {
            clicked["Номер"] = tries + 1
            actions++
            numberRect = android.graphics.Rect(
                targetX - 120, targetY - 80, targetX + 120, targetY + 80
            )
            stageAt = SystemClock.elapsedRealtime()
            nextAt = stageAt + FarePilot.STEP_DELAY_MS * 3
        } else {
            log(service, "нажатие по координатам не вышло: ${Hands.lastReport}")
            retry(service)
        }
    }

    /**
     * Одиночное нажатие в точке — жест службы спец. возможностей.
     *
     * Android может и отменить жест (системная зона, анимация, заблокированный
     * экран). Раньше мы этого не видели и считали, что нажали, — теперь отмена
     * попадает в «Журнал оплаты».
     */
    private fun tap(service: AccessibilityService, x: Int, y: Int): Boolean {
        // общий «палец» Джарвиса: путь в один пиксель. Прежнее касание из одного
        // moveTo() имело нулевую длину, и Android его не выполнял — отсюда
        // «ничего не нажимает».
        val ok = Hands.tap(x, y, 90)
        log(service, "жест ($x, $y): ${Hands.lastReport.ifBlank { if (ok) "отправлен" else "не принят" }}")
        return ok
    }

    /** Подсказка поля ввода — по ней видно, то ли это поле. */
    private fun hintOf(node: AccessibilityNodeInfo?): String = try {
        node?.hintText?.toString() ?: ""
    } catch (e: Throwable) {
        ""
    }

    /** Похоже ли поле на поле номера поездки. */
    private fun looksLikeCodeField(node: AccessibilityNodeInfo): Boolean {
        val hint = FarePilot.norm(hintOf(node))
        if (hint.isNotEmpty() &&
            (hint.contains("номер") || hint.contains("код") || hint.contains("5"))
        ) return true
        val text = FarePilot.norm(try { node.text?.toString() } catch (e: Throwable) { null })
        return text.contains("номер") || text.contains("код")
    }

    /**
     * Вписать номер: сначала настоящее касание по полю (человек тоже сначала
     * нажимает поле), потом фокус и ACTION_SET_TEXT. Успех — только если текст
     * действительно оказался в поле: раньше «успехом» считался сам вызов.
     */
    private fun fillField(service: AccessibilityService, field: AccessibilityNodeInfo, code: String): Boolean {
        tapCenterOf(service, field)
        try {
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        } catch (e: Throwable) { }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
        }
        try {
            field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (e: Throwable) {
            return false
        }
        val now = try { field.text?.toString() } catch (e: Throwable) { null }
        if (FarePilot.fieldHolds(now, code)) {
            if (!looksLikeCodeField(field)) {
                log(service, "вписал в поле без подсказки номера — проверьте, то ли это поле")
            }
            return true
        }
        // второй заход: фокус + посимвольно через те же ACTION_SET_TEXT
        return try {
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            FarePilot.fieldHolds(try { field.text?.toString() } catch (e: Throwable) { null }, code)
        } catch (e: Throwable) {
            false
        }
    }

    /**
     * Сетка из четырёх кнопок оплаты (QR, Bluetooth, NFC, Номер).
     *
     * Когда в дереве нет ни одной подписи (всё нарисовано картинками),
     * считаем прямоугольники кликабельных карточек: две сверху, две снизу.
     * Четвёртая по порядку — «Номер». Нижнюю панель и «липкие» кнопки
     * (там могут быть денежные) в расчёт не берём.
     */
    private fun tapChipGridByLayout(service: AccessibilityService, nodes: List<AccessibilityNodeInfo>) {
        val m = service.resources.displayMetrics
        val w = m.widthPixels
        val h = m.heightPixels
        val cards = ArrayList<android.graphics.Rect>()
        for (n in nodes) {
            val clickable = try { n.isClickable } catch (e: Throwable) { false }
            if (!clickable) continue
            val r = android.graphics.Rect()
            try {
                n.getBoundsInScreen(r)
            } catch (e: Throwable) {
                continue
            }
            if (r.width() <= 0 || r.height() <= 0) continue
            if (r.width() < w * 0.20 || r.width() > w * 0.72) continue
            if (r.height() < h * 0.05 || r.height() > h * 0.30) continue
            if (r.top < h * 0.10 || r.bottom > h * 0.86) continue
            // убираем вложенные: одна карточка — один прямоугольник
            var overlaps = false
            for (c in cards) {
                if (android.graphics.Rect.intersects(c, r)) overlaps = true
            }
            if (!overlaps) cards.add(r)
        }
        if (cards.size < 4) {
            log(service, "сетку карточек не разобрал: нашёл ${cards.size} (жду и пробую лист)")
            return
        }
        val order = FarePilot.gridOrder(cards.map { it.centerX() to it.centerY() }, h)
        val (targetX, targetY) = order[3]
        log(
            service,
            "нет подписей — жму четвёртую карточку сетки: ($targetX, " +
                "$targetY), всего карточек ${cards.size}"
        )
        if (tap(service, targetX, targetY)) {
            clicked["Номер"] = 1
            actions++
            stage = FarePilot.Stage.FILL
            stageAt = SystemClock.elapsedRealtime()
            nextAt = stageAt + FarePilot.STEP_DELAY_MS * 3
        } else {
            retry(service)
        }
    }

    private fun giveUp(service: AccessibilityService, why: String) {
        if (reason.isBlank()) reason = "нет кнопки"
        log(service, "стоп: $why")
        finish(service, false)
    }

    private fun retry(service: AccessibilityService) {
        val elapsed = if (startedAt == 0L) 0L else SystemClock.elapsedRealtime() - startedAt
        if (elapsed > FarePilot.MAX_MS / 3) {
            finish(service, false)
        } else {
            nextAt = SystemClock.elapsedRealtime() + FarePilot.STEP_DELAY_MS
        }
    }

    /**
     * Нажать узел.
     *
     * Сначала — обычное ACTION_CLICK по ближайшему кликабельному предку.
     * Если его нет или он не сработал (кастомный/Compose-экран, вкладка без
     * обработчика доступности), жмём пальцем по центру прямоугольника узла:
     * для человека это то же самое нажатие, только через жест службы.
     */
    private fun click(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            val clickable = try { current.isClickable } catch (e: Throwable) { false }
            if (clickable) {
                val ok = try {
                    current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (e: Throwable) {
                    false
                }
                if (ok) return true
                if (tapCenterOf(service, current)) {
                    log(service, "ACTION_CLICK не сработал — нажал жестом по центру")
                    return true
                }
                return false
            }
            current = try { current.parent } catch (e: Throwable) { null }
            depth++
        }
        if (tapCenterOf(service, node)) {
            log(service, "кликабельного предка нет — нажал жестом по центру узла")
            return true
        }
        return false
    }

    /** Нажатие по центру прямоугольника узла. */
    private fun tapCenterOf(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        val rect = android.graphics.Rect()
        try {
            node.getBoundsInScreen(rect)
        } catch (e: Throwable) {
            return false
        }
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return tap(service, rect.centerX(), rect.centerY())
    }

    /** Вписать номер в поле: фокус + ACTION_SET_TEXT (работает без клавиатуры). */
    private fun fill(field: AccessibilityNodeInfo, code: String): Boolean = try {
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    } catch (e: Throwable) {
        false
    }

    private fun isEditable(node: AccessibilityNodeInfo): Boolean = try {
        node.isEditable || node.className?.toString()?.contains("EditText") == true
    } catch (e: Throwable) {
        false
    }

    private fun walk(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (depth > 24 || out.size > 400) return
        out.add(node)
        val count = try { node.childCount } catch (e: Throwable) { 0 }
        for (i in 0 until count) {
            val child = try { node.getChild(i) } catch (e: Throwable) { null } ?: continue
            walk(child, out, depth + 1)
        }
    }

    /**
     * Конец сессии: экран больше не читаем, человеку говорим, что дальше.
     * [filled] = номер вписан, осталась кнопка подтверждения.
     */
    private fun finish(service: AccessibilityService, filled: Boolean) {
        if (finished) return
        finished = true
        log(service, if (filled) "готово: номер в поле" else "не вышло: $stage")
        FarePilot.stop()
        val text = if (filled) {
            FarePilot.filledSpeech(FarePilot.lastCode)
        } else {
            FarePilot.failedSpeech(reason)
        }
        try {
            if (Prefs.ttsOn(service)) Speaker.once(service.applicationContext, text)
        } catch (e: Throwable) { }
    }
}
