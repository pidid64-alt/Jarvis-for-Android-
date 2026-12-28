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
        val seen = HashSet<AccessibilityNodeInfo>()
        for (root in rootsOf(service)) {
            if (!seen.add(root)) continue
            walk(root, nodes, 0)
        }
        if (nodes.isEmpty()) {
            retry(service)
            return
        }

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
                if (field != null && fill(field, code)) {
                    log(service, "вписал номер в поле")
                    stage = FarePilot.Stage.DONE
                    finish(service, true)
                } else {
                    log(service, "поле есть, но записать не вышло")
                    retry(service)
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
            val active = try { service.rootInActiveWindow } catch (e: Throwable) { null }
            if (active != null) out.add(active)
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
        if (times >= 1) {
            log(service, "«$target» уже нажимал — второй раз не жму")
            return true
        }
        if (click(node)) {
            clicked[target] = times + 1
            actions++
            stage = FarePilot.after(if (target == "Номер") FarePilot.Step.OPEN_NUMBER else FarePilot.Step.OPEN_PAYMENT)
            stageAt = SystemClock.elapsedRealtime()
            lastActionAt = stageAt
            nextAt = lastActionAt + FarePilot.STEP_DELAY_MS * 2
            log(service, "нажал «$target» (видел: ${label?.take(20)}), стадия $stage")
            return true
        }
        log(service, "«$target» не нажался")
        return false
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
        if (clicked["Номер"] != null) {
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
        log(service, "жму «Номер» по расположению: ($targetX, $targetY), qr=$qr bt=$bt nfc=$nfc")
        if (tap(service, targetX, targetY)) {
            clicked["Номер"] = 1
            actions++
            stage = FarePilot.Stage.FILL
            stageAt = SystemClock.elapsedRealtime()
            nextAt = stageAt + FarePilot.STEP_DELAY_MS * 3
        } else {
            log(service, "нажатие по координатам не вышло")
            retry(service)
        }
    }

    /** Одиночное нажатие в точке — жест службы спец. возможностей. */
    private fun tap(service: AccessibilityService, x: Int, y: Int): Boolean = try {
        val path = android.graphics.Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        service.dispatchGesture(
            android.accessibilityservice.GestureDescription.Builder()
                .addStroke(
                    android.accessibilityservice.GestureDescription.StrokeDescription(
                        path, 0, 90
                    )
                )
                .build(),
            null, null
        )
        true
    } catch (e: Throwable) {
        false
    }

    private fun giveUp(service: AccessibilityService, why: String) {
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

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            val clickable = try { current.isClickable } catch (e: Throwable) { false }
            if (clickable) {
                return try {
                    current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (e: Throwable) {
                    false
                }
            }
            current = try { current.parent } catch (e: Throwable) { null }
            depth++
        }
        return false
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
        val text = if (filled) FarePilot.filledSpeech(FarePilot.lastCode) else FarePilot.failedSpeech()
        try {
            if (Prefs.ttsOn(service)) Speaker.once(service.applicationContext, text)
        } catch (e: Throwable) { }
    }
}
