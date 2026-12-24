package kz.jarvis.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Рисует QR-код для подключения к сети Джарвисов.
 * Матрицу считает [QrCode] — настоящий QR, считываемый любым сканером.
 */
class QrView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var matrix: QrCode.Matrix? = null
    private var error: String? = null

    private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF05070D.toInt() }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }

    fun setText(text: String?) {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) {
            matrix = null
            error = "нет данных"
        } else {
            val m = QrCode.encode(t, QrCode.Ecc.L)
            matrix = m
            error = if (m == null) "слишком длинное приглашение" else null
        }
        invalidate()
    }

    /** Для подписи под картинкой: почему QR не построился. */
    fun errorText(): String? = error

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = when {
            w > 0 && h > 0 -> minOf(w, h)
            w > 0 -> w
            h > 0 -> h
            else -> 240
        }
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val m = matrix
        if (m == null) {
            canvas.drawColor(0x00000000)
            return
        }
        // «тихая зона» вокруг кода — иначе сканеры путаются
        val pad = width / 20f
        val inner = width - pad * 2
        val cell = inner / m.size
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), light)
        for (row in 0 until m.size) {
            for (col in 0 until m.size) {
                if (!m.dark(row, col)) continue
                val left = pad + col * cell
                val top = pad + row * cell
                canvas.drawRect(left, top, left + cell + 0.5f, top + cell + 0.5f, dark)
            }
        }
    }

    override fun onDetachedFromWindow() {
        matrix = null
        super.onDetachedFromWindow()
    }
}
