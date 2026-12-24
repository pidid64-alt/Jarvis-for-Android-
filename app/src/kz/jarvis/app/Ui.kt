package kz.jarvis.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Мелкие помощники для новых экранов: карточки, строки, кнопки в тёмном
 * стиле Джарвиса. Всё строится кодом, чтобы не плодить одинаковые layout-ы.
 */
object Ui {

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    fun card(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(c.getColor(R.color.panel))
            cornerRadius = dp(c, 14).toFloat()
            setStroke(dp(c, 1), c.getColor(R.color.cyan_dim))
        }
        setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(c, 10)
        layoutParams = lp
    }

    fun title(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        setTextColor(c.getColor(R.color.cyan_bright))
        textSize = 15f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(0, 0, 0, dp(c, 6))
    }

    fun body(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        setTextColor(c.getColor(R.color.text_main))
        textSize = 14f
        setLineSpacing(dp(c, 2).toFloat(), 1f)
    }

    fun dim(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        setTextColor(c.getColor(R.color.text_dim))
        textSize = 12.5f
    }

    fun button(c: Context, text: String, filled: Boolean = false): Button = Button(c).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        setTextColor(
            if (filled) c.getColor(R.color.bg) else c.getColor(R.color.cyan_bright)
        )
        background = GradientDrawable().apply {
            cornerRadius = dp(c, 10).toFloat()
            if (filled) {
                setColor(c.getColor(R.color.cyan))
            } else {
                setColor(c.getColor(R.color.panel_light))
                setStroke(dp(c, 1), c.getColor(R.color.cyan_dim))
            }
        }
        val lp = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        lp.marginEnd = dp(c, 6)
        layoutParams = lp
        minHeight = 0
        minimumHeight = dp(c, 40)
        setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8))
    }

    fun buttonRow(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    /** Кликабельная строка: заголовок + подпись, справа стрелка. */
    fun row(
        c: Context,
        head: String,
        sub: String,
        onClick: (() -> Unit)?
    ): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            setColor(c.getColor(R.color.panel_light))
            cornerRadius = dp(c, 10).toFloat()
            setStroke(dp(c, 1), Color.argb(60, 51, 214, 255))
        }
        setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(c, 8)
        layoutParams = lp
        val texts = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(c).apply {
                text = head
                setTextColor(c.getColor(R.color.text_main))
                textSize = 14.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            })
            if (sub.isNotBlank()) addView(TextView(c).apply {
                text = sub
                setTextColor(c.getColor(R.color.text_dim))
                textSize = 12f
                setPadding(0, dp(c, 2), 0, 0)
            })
        }
        addView(texts)
        if (onClick != null) {
            addView(TextView(c).apply {
                text = "›"
                setTextColor(c.getColor(R.color.cyan))
                textSize = 20f
            })
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun scrollColumn(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 20))
    }

    fun header(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        setTextColor(c.getColor(R.color.cyan))
        textSize = 18f
        letterSpacing = 0.18f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(dp(c, 16), dp(c, 14), dp(c, 8), dp(c, 4))
    }

    fun hint(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        setTextColor(c.getColor(R.color.amber))
        textSize = 12.5f
        setPadding(dp(c, 16), dp(c, 2), dp(c, 16), dp(c, 8))
    }

    fun space(c: Context, height: Int = 8): View = View(c).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(c, height)
        )
    }

    fun toast(c: Context, text: String) {
        android.widget.Toast.makeText(c, text, android.widget.Toast.LENGTH_LONG).show()
    }
}
