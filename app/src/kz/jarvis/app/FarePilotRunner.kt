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
        val root = service.rootInActiveWindow ?: run {
            retry(service)
            return
        }
        val nodes = ArrayList<AccessibilityNodeInfo>()
        walk(root, nodes, 0)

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

        when (FarePilot.plan(screen)) {
            FarePilot.Step.DONE -> finish(service, true)
            FarePilot.Step.FILL -> {
                if (field != null && fill(field, code)) finish(service, true) else retry(service)
            }
            FarePilot.Step.OPEN_NUMBER -> clickByText(service, nodes, "Номер")
            FarePilot.Step.OPEN_PAYMENT -> clickByText(service, nodes, "Оплата")
            FarePilot.Step.WAIT -> retry(service)
        }
    }

    /** Нажать узел с нужным текстом — и никогда денежный. */
    private fun clickByText(
        service: AccessibilityService,
        nodes: List<AccessibilityNodeInfo>,
        target: String
    ) {
        var found: AccessibilityNodeInfo? = null
        for (n in nodes) {
            val text = try { n.text?.toString() } catch (e: Throwable) { null }
            val desc = try { n.contentDescription?.toString() } catch (e: Throwable) { null }
            if (FarePilot.canClick(text, target) || FarePilot.canClick(desc, target)) {
                found = n
                break
            }
        }
        val node = found ?: run {
            retry(service)
            return
        }
        // страховка уже по самому узлу: деньги не трогаем ни при каких условиях
        val label = try { node.text?.toString() ?: node.contentDescription?.toString() } catch (e: Throwable) { null }
        if (FarePilot.isForbidden(label)) {
            finish(service, false)
            return
        }
        if (click(node)) {
            actions++
            lastActionAt = SystemClock.elapsedRealtime()
            nextAt = lastActionAt + FarePilot.STEP_DELAY_MS * 2
        } else {
            retry(service)
        }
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
        FarePilot.stop()
        val text = if (filled) FarePilot.filledSpeech(FarePilot.lastCode) else FarePilot.failedSpeech()
        try {
            if (Prefs.ttsOn(service)) Speaker.once(service.applicationContext, text)
        } catch (e: Throwable) { }
    }
}
