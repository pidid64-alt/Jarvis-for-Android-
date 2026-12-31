package kz.jarvis.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * «Руки» Джарвиса: системные жесты через сервис спец. возможностей.
 * Без него Android не даёт закрывать чужие окна — отсюда и была тишина
 * на «закрой это».
 */
object Hands {

    @Volatile
    private var bound: AccessibilityService? = null

    fun bind(s: AccessibilityService) {
        bound = s
    }

    fun unbind(s: AccessibilityService) {
        if (bound === s) bound = null
    }

    /** Сервис жив и может жать «Назад» / «Домой». */
    fun connected(): Boolean = bound != null

    /** Пользователь включил наш сервис в системном списке. */
    fun enabled(c: Context): Boolean = try {
        AutoSend.enabled(c)
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------- нажатие в точке
    //
    // Раньше «касание» собиралось из одного moveTo(x, y) — у такого пути нулевая
    // длина, и Android жест не выполняет: нажатия по координатам молча не
    // происходили (оплата, WhatsApp, «нажми 300 800»). Теперь путь — отрезок в
    // один пиксель, это настоящее касание.

    /** Размер экрана в пикселях (как его видит служба). */
    fun size(): Pair<Int, Int> {
        val s = bound ?: return 1080 to 1920
        return try {
            val m = s.resources.displayMetrics
            m.widthPixels to m.heightPixels
        } catch (_: Throwable) {
            1080 to 1920
        }
    }

    /** Что было с последним нажатием — для честного ответа. */
    @Volatile
    var lastReport: String = ""
        private set

    /**
     * Коснуться точки экрана. [durationMs] — сколько держим палец.
     *
     * Возвращает true, только если система жест приняла; отмену видно по
     * [lastReport].
     */
    fun tap(x: Int, y: Int, durationMs: Long = 60): Boolean {
        val s = bound ?: run {
            lastReport = "служба спец. возможностей не подключена"
            return false
        }
        val (w, h) = size()
        val cx = x.coerceIn(0, (w - 1).coerceAtLeast(0))
        val cy = y.coerceIn(0, (h - 1).coerceAtLeast(0))
        val gesture = try {
            val path = android.graphics.Path().apply {
                moveTo(cx.toFloat(), cy.toFloat())
                // один пиксель вправо: путь нулевой длины Android не выполняет
                lineTo(cx.toFloat() + 1f, cy.toFloat())
            }
            android.accessibilityservice.GestureDescription.Builder()
                .addStroke(
                    android.accessibilityservice.GestureDescription.StrokeDescription(
                        path, 0, durationMs.coerceIn(20, 600)
                    )
                )
                .build()
        } catch (e: Throwable) {
            lastReport = "жест не собрался: ${e.message?.take(50)}"
            return false
        }
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gesture: android.accessibilityservice.GestureDescription?) {
                lastReport = "касание ($cx, $cy) выполнено"
            }

            override fun onCancelled(gesture: android.accessibilityservice.GestureDescription?) {
                lastReport = "касание ($cx, $cy) отменено системой"
            }
        }
        // dispatchGesture отказывает, если предыдущий жест ещё идёт (наш же
        // свайп или нажатие в другом месте). Раньше этот отказ терялся и
        // нажатие «не происходило». Теперь — три попытки с паузой.
        var ok = false
        var attempts = 0
        while (attempts < 3 && !ok) {
            attempts++
            val run = {
                try {
                    s.dispatchGesture(gesture, callback, null)
                } catch (e: Throwable) {
                    lastReport = "жест не отправился: ${e.message?.take(50)}"
                    false
                }
            }
            ok = if (Looper.myLooper() == Looper.getMainLooper()) {
                run()
            } else {
                // dispatchGesture спокойнее, когда его зовут с главного потока
                var res = false
                val done = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    res = run()
                    done.countDown()
                }
                done.await(900, TimeUnit.MILLISECONDS)
                res
            }
            if (!ok) {
                try { Thread.sleep(160) } catch (e: InterruptedException) { }
            }
        }
        if (!ok) lastReport = "система не приняла жест ($attempts попытки)"
        else if (lastReport.isEmpty()) lastReport = "касание ($cx, $cy) отправлено"
        return ok
    }

    /** Касание по долям экрана: 0..1 от ширины и высоты. */
    fun tapFraction(fx: Double, fy: Double, durationMs: Long = 60): Boolean {
        val (w, h) = size()
        val x = (w * fx.coerceIn(0.0, 1.0)).toInt()
        val y = (h * fy.coerceIn(0.0, 1.0)).toInt()
        return tap(x, y, durationMs)
    }

    fun act(kind: WindowCmd.Kind): Boolean = when (kind) {
        WindowCmd.Kind.BACK, WindowCmd.Kind.CLOSE ->
            global(AccessibilityService.GLOBAL_ACTION_BACK)
        WindowCmd.Kind.HOME ->
            global(AccessibilityService.GLOBAL_ACTION_HOME)
        WindowCmd.Kind.RECENTS ->
            global(AccessibilityService.GLOBAL_ACTION_RECENTS)
    }

    private fun global(code: Int): Boolean {
        val s = bound ?: return false
        return try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                s.performGlobalAction(code)
            } else {
                var ok = false
                val done = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    ok = try {
                        s.performGlobalAction(code)
                    } catch (_: Throwable) {
                        false
                    }
                    done.countDown()
                }
                done.await(800, TimeUnit.MILLISECONDS)
                ok
            }
        } catch (_: Throwable) {
            false
        }
    }
}
