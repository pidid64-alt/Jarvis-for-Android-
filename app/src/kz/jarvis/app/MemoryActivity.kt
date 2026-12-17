package kz.jarvis.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

/** User-controlled memory management: explicit save, search, inspect, delete and clear. */
class MemoryActivity : Activity() {
    private lateinit var enabled: Switch
    private lateinit var input: EditText
    private lateinit var search: EditText
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            setBackgroundColor(0xFF05070D.toInt())
        }
        root.addView(TextView(this).apply {
            text = "J.A.R.V.I.S.  /  MEMORY"
            textSize = 22f
            setTextColor(0xFF33D6FF.toInt())
            setPadding(0, 0, 0, dp(10))
        })
        root.addView(TextView(this).apply {
            text = "Память выключена по умолчанию. История диалогов не сохраняется автоматически. Добавляйте только то, что хотите сохранить. Записи шифруются Android Keystore."
            textSize = 14f
            setTextColor(0xFFE6F1FF.toInt())
        })
        enabled = Switch(this).apply {
            text = "Разрешить JARVIS использовать сохранённые записи"
            setTextColor(0xFFE6F1FF.toInt())
            isChecked = Prefs.memoryEnabled(this@MemoryActivity)
        }
        root.addView(enabled)
        enabled.setOnCheckedChangeListener { _, checked ->
            Prefs.setMemoryEnabled(this, checked)
            refresh()
        }
        input = EditText(this).apply {
            hint = "Например: предпочитаю ответы кратко и по-русски"
            setTextColor(0xFFE6F1FF.toInt())
            setHintTextColor(0xFF8FA8C0.toInt())
            maxLines = 3
        }
        root.addView(input)
        root.addView(button("СОХРАНИТЬ В ПАМЯТЬ").apply {
            setOnClickListener {
                if (!enabled.isChecked) {
                    toast("Сначала разрешите использование памяти")
                } else if (MemoryStore.add(this@MemoryActivity, input.text.toString())) {
                    input.text.clear()
                    toast("Запись сохранена")
                    refresh()
                } else toast("Не удалось сохранить запись: проверьте Android Keystore")
            }
        })
        search = EditText(this).apply {
            hint = "Поиск по сохранённым записям"
            setTextColor(0xFFE6F1FF.toInt())
            setHintTextColor(0xFF8FA8C0.toInt())
            setSingleLine(true)
        }
        root.addView(search)
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(button("ОЧИСТИТЬ ВСЮ ПАМЯТЬ").apply {
            setOnClickListener {
                AlertDialog.Builder(this@MemoryActivity)
                    .setTitle("Удалить все записи?")
                    .setMessage("Это действие нельзя отменить.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Удалить") { _, _ ->
                        MemoryStore.clear(this@MemoryActivity)
                        refresh()
                    }.show()
            }
        })
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val all = MemoryStore.search(this, search.text.toString())
        if (all.isEmpty()) {
            list.addView(TextView(this).apply {
                text = if (MemoryStore.entries(this@MemoryActivity).isEmpty()) "Память пуста." else "Ничего не найдено."
                setTextColor(0xFF8FA8C0.toInt())
                setPadding(0, dp(14), 0, dp(14))
            })
            return
        }
        all.asReversed().forEach { entry ->
            val row = Button(this).apply {
                val whenText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(entry.createdAt))
                text = "$whenText\n${entry.text}"
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(0xFFE6F1FF.toInt())
                backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF0B1524.toInt())
                setOnClickListener {
                    AlertDialog.Builder(this@MemoryActivity)
                        .setTitle("Сохранённая запись")
                        .setMessage(entry.text)
                        .setNegativeButton("Закрыть", null)
                        .setNeutralButton("Удалить") { _, _ ->
                            MemoryStore.delete(this@MemoryActivity, entry.id)
                            refresh()
                        }.show()
                }
            }
            list.addView(row, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            })
        }
    }

    private fun button(text: String) = Button(this).apply {
        this.text = text
        setTextColor(0xFF7FE9FF.toInt())
        backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF0B1524.toInt())
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
