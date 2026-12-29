package kz.jarvis.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.os.SystemClock
import android.os.PowerManager

/**
 * Сервис специальных возможностей «Джарвис — автоотправка».
 *
 * Android не даёт обычному приложению жать кнопки в чужих окнах. Этот сервис:
 *  1. жмёт «Отправить» в WhatsApp, когда сам Джарвис начал отправку
 *     (см. AutoSend.arm);
 *  2. выполняет системные жесты «Назад» / «Домой» / недавние — команда
 *     «закрой это» (см. Hands).
 *
 * Включается один раз: Настройки → Спец. возможности → «Джарвис —
 * автоотправка».
 */
class AutoSendService : AccessibilityService() {
    private var lastScreenReview = 0L
    private var lastScreenText = ""

    /**
     * Свой такт для оплаты.
     *
     * Приложения на Compose и «нарисованных» экранах молчат: после первого
     * нажатия события о смене содержимого могут не приходить, и служба,
     * которая ждёт только их, просто стоит. Поэтому во время сессии
     * «оплати проезд» раз в 400 мс сами смотрим экран — независимо от того,
     * прислал ли Android событие.
     */
    private var pilotThread: android.os.HandlerThread? = null
    private var pilotHandler: android.os.Handler? = null

    private val pilotTick = object : Runnable {
        override fun run() {
            val active = try { FarePilot.active } catch (e: Throwable) { false }
            if (active) {
                try {
                    FarePilotRunner.tick(this@AutoSendService)
                } catch (e: Throwable) { }
            }
            // В покое такт редкий: обход дерева — не бесплатное удовольствие,
            // а держать его на главном потоке нельзя, интерфейс дёргается.
            try {
                pilotHandler?.postDelayed(this, if (active) TICK_MS else IDLE_MS)
            } catch (e: Throwable) { }
        }
    }

    private fun startTicker() {
        stopTicker()
        val thread = android.os.HandlerThread("fare-pilot").apply { start() }
        pilotThread = thread
        val handler = android.os.Handler(thread.looper)
        pilotHandler = handler
        handler.postDelayed(pilotTick, TICK_MS)
    }

    private fun stopTicker() {
        try {
            pilotHandler?.removeCallbacksAndMessages(null)
        } catch (e: Throwable) { }
        pilotHandler = null
        try {
            pilotThread?.quitSafely()
        } catch (e: Throwable) { }
        pilotThread = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        // «оплати проезд»: доводим до поля ввода в приложении оплаты.
        // Вне этой команды FarePilot.active = false и служба к Avtobys не лезет.
        if (FarePilot.active && pkg == FarePilot.targetPackage) {
            try {
                FarePilotRunner.onEvent(this, pkg)
            } catch (e: Throwable) { }
        }
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return
        try {
            if (WaCall.waiting() && pkg == WaCall.targetPkg) tryClickWaCall()
            if (AutoSend.active() && pkg == AutoSend.targetPkg()) tryClickSend()
            if (Prefs.screenWatch(this) && pkg != packageName) maybeDiscussScreen()
        } catch (e: Throwable) {
            // не роняем процесс из-за одного странного окна или ответа сети
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Hands.bind(this)
        applyFlags()
        // такт оплаты: пока сессии нет, tick сразу выходит
        startTicker()
    }

    /**
     * Флаги и типы событий ставим ещё и в рантайме.
     *
     * В XML они уже прописаны, но Android применяет настройки службы в момент
     * включения галочки: у человека, который обновил приложение, в системе
     * мог остаться старый набор — без [FLAG_INCLUDE_NOT_IMPORTANT_VIEWS]
     * кнопки Compose-экранов в дерево не попадают вовсе. Здесь мы
     * досдвигаем их сами (права службы это позволяют) и пишем итог в журнал,
     * чтобы «Журнал оплаты» показывал, с какими флагами она работает.
     */
    private fun applyFlags() {
        try {
            val info = serviceInfo ?: return
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            info.eventTypes = info.eventTypes or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED
            info.notificationTimeout = 100
            serviceInfo = info
            AutoLog.add(
                this,
                "оплата: служба готова, флаги ${info.flags}, события ${info.eventTypes}"
            )
        } catch (e: Throwable) {
            AutoLog.add(this, "оплата: флаги не применились: ${e.message?.take(40)}")
        }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Hands.unbind(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stopTicker()
        Hands.unbind(this)
        super.onDestroy()
    }

    override fun onInterrupt() {}

    private companion object {
        /** Как часто Джарвис сам смотрит на экран во время оплаты. */
        const val TICK_MS = 450L

        /** Как часто проверяется, не началась ли сессия оплаты. */
        const val IDLE_MS = 3_000L
    }

    /** Опциональный режим: не снимает скриншоты, а читает только доступный текст UI. */
    private fun maybeDiscussScreen() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastScreenReview < 5 * 60_000L) return
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        if (!pm.isInteractive || !Llm.ready(this)) return
        val root = rootInActiveWindow ?: return
        val text = collectVisibleText(root).trim().replace(Regex("\\s+"), " ").take(1800)
        if (text.length < 40 || text == lastScreenText) return
        lastScreenReview = now
        lastScreenText = text
        Thread {
            val answer = try {
                Llm.complete(this, "Ты наблюдаешь экран владельца. Если видишь понятную тему, которую уместно обсудить, ответь одной короткой фразой по-русски. Если повода нет, верни ровно NO.", "Текст экрана: $text", maxTokens = 80)
            } catch (_: Throwable) { "NO" }
            val clean = answer.trim()
            if (clean.isNotEmpty() && !clean.equals("NO", true) && clean.length < 220) {
                try { Speaker.once(applicationContext, clean) } catch (_: Throwable) { }
            }
        }.start()
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo): String {
        val out = StringBuilder()
        fun walk(n: AccessibilityNodeInfo) {
            n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.append(it).append(' ') }
            n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.append(it).append(' ') }
            for (i in 0 until n.childCount) {
                try { n.getChild(i)?.let { ch -> walk(ch); ch.recycle() } } catch (_: Throwable) { }
                if (out.length > 2200) return
            }
        }
        walk(node)
        return out.toString()
    }

    /**
     * Звонок в WhatsApp: ищет кнопку «Звонок» / «Видеозвонок» в открытом чате
     * и жмёт её. Подписи кнопок живут в [WaCall.matchesButton] — там же
     * отсекается «видео» для аудиозвонка и наоборот.
     */
    private fun tryClickWaCall() {
        val root = rootInActiveWindow ?: return
        val video = WaCall.wantVideo
        var found: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 30) return
            val desc = try { n.contentDescription?.toString() } catch (e: Throwable) { null }
            val text = try { n.text?.toString() } catch (e: Throwable) { null }
            if (WaCall.matchesButton(desc, video) || WaCall.matchesButton(text, video)) {
                found = n
                return
            }
            val count = try { n.childCount } catch (e: Throwable) { 0 }
            for (i in 0 until count) {
                val ch = try { n.getChild(i) } catch (e: Throwable) { null } ?: continue
                walk(ch, depth + 1)
            }
        }
        walk(root, 0)
        var node = found
        var depth = 0
        while (node != null && depth < 5) {
            if (try { node.isClickable } catch (e: Throwable) { false }) {
                if (try { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (e: Throwable) { false }) {
                    WaCall.markClicked()
                }
                return
            }
            node = try { node.parent } catch (e: Throwable) { null }
            depth++
        }
    }

    /** Ищет кнопку отправки и жмёт её, если текст уже вставлен в поле ввода. */
    private fun tryClickSend() {
        val root = rootInActiveWindow ?: return
        val want = AutoSend.expectedText() ?: return
        if (want.isNotBlank() && !hasComposerText(root, want)) return  // текст ещё не вставлен
        val target = findSendButton(root) ?: return
        if (target.isEnabled && target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            AutoSend.markClicked()
        }
    }

    /** Есть ли уже набранный текст в поле ввода (EditText). */
    private fun hasComposerText(root: AccessibilityNodeInfo, want: String): Boolean {
        var found = false
        fun walk(n: AccessibilityNodeInfo) {
            if (found) return
            val cls = n.className?.toString().orEmpty()
            if (cls.endsWith("EditText")) {
                val t = n.text?.toString()?.trim().orEmpty()
                if (t == want || (want.length >= 6 && t.contains(want))) found = true
            }
            for (i in 0 until n.childCount) {
                val ch = try {
                    n.getChild(i)
                } catch (e: Exception) {
                    null
                }
                if (ch != null) {
                    walk(ch)
                    ch.recycle()
                }
            }
        }
        try {
            walk(root)
        } catch (e: Throwable) { }
        return found
    }

    /** Находит кликабельную кнопку отправки (по view-id или подписи). */
    private fun findSendButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // 1) точный view-id кнопки отправки WhatsApp / WhatsApp Business
        for (pkg in ChatMedia.WA_PACKAGES.map { it.first }) {
            val byId = try {
                root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
            } catch (e: Exception) {
                null
            }
            if (!byId.isNullOrEmpty()) return byId.first()
        }
        // 2) обход: кликабельная кнопка с подписью «send»/«отправить» или id со «send»
        val names = setOf("send", "отправить", "отправ", "snd", "done", "послать")
        var best: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo) {
            if (best != null) return
            if (n.isClickable) {
                val desc = n.contentDescription?.toString()?.lowercase()?.trim().orEmpty()
                val vid = n.viewIdResourceName?.lowercase().orEmpty()
                val txt = n.text?.toString()?.lowercase()?.trim().orEmpty()
                if (desc in names || txt in names || vid.contains(":id/send") || vid.contains(":id/single_btn")) {
                    best = n
                    return
                }
            }
            for (i in 0 until n.childCount) {
                val ch = try {
                    n.getChild(i)
                } catch (e: Exception) {
                    null
                }
                if (ch != null) {
                    walk(ch)
                    ch.recycle()
                }
            }
        }
        try {
            walk(root)
        } catch (e: Throwable) { }
        return best
    }
}
