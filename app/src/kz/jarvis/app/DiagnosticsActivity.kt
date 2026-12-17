package kz.jarvis.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.StatFs
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** On-demand diagnostics. It samples once per tap; no periodic polling or wake lock. */
class DiagnosticsActivity : Activity() {
    private lateinit var report: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            setBackgroundColor(0xFF05070D.toInt())
        }
        root.addView(TextView(this).apply {
            text = "J.A.R.V.I.S.  /  DIAGNOSTICS"
            textSize = 22f
            setTextColor(0xFF33D6FF.toInt())
        })
        report = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFE6F1FF.toInt())
            setTextIsSelectable(true)
            setPadding(0, dp(14), 0, dp(14))
        }
        val scroll = ScrollView(this).apply { addView(report) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply {
            text = "ОБНОВИТЬ ДАННЫЕ"
            setTextColor(0xFF7FE9FF.toInt())
            gravity = Gravity.CENTER
            setOnClickListener { refresh() }
        })
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
        val processMemory = Debug.MemoryInfo()
        Debug.getMemoryInfo(processMemory)
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val tempTenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val temp = if (tempTenths >= 0) String.format(Locale.US, "%.1f °C (батарея)", tempTenths / 10f) else "недоступна"
        val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork
        val caps = network?.let(connectivity::getNetworkCapabilities)
        val networkText = when {
            caps == null -> "нет активной сети"
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "интернет подтверждён"
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "сеть есть, интернет не подтверждён"
            else -> "подключение без интернета"
        }
        val provider = Prefs.provider(this)
        val keyState = if (Llm.ready(this)) "настроен" else "не настроен"
        val storage = StatFs(filesDir.absolutePath).availableBytes / (1024L * 1024L)
        val mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val text = buildString {
            appendLine("ПАМЯТЬ")
            appendLine("Процесс: ${processMemory.totalPss / 1024} MiB PSS")
            appendLine("Устройство свободно: ${memory.availMem / (1024L * 1024L)} / ${memory.totalMem / (1024L * 1024L)} MiB")
            appendLine("Порог низкой памяти ОС: ${memory.threshold / (1024L * 1024L)} MiB")
            appendLine("\nПРОЦЕССОР")
            appendLine("CPU time процесса: ${Process.getElapsedCpuTime() / 1000}s накопительно; процент CPU не измеряется этим экраном")
            appendLine("\nБАТАРЕЯ")
            appendLine("Уровень: ${percent?.let { "$it%" } ?: "недоступен"}")
            appendLine("Температура батареи: $temp")
            appendLine("\nСЕТЬ И ИИ")
            appendLine("Сеть: $networkText")
            appendLine("Провайдер: ${provider.name} · ${Prefs.model(this@DiagnosticsActivity, provider)}")
            appendLine("Ключ/локальная модель: $keyState")
            appendLine("\nСЛУЖБЫ И РАЗРЕШЕНИЯ")
            appendLine("Wake-word настройка: ${if (Prefs.wakeOn(this@DiagnosticsActivity)) "включена" else "выключена"}; RECORD_AUDIO: ${if (mic) "выдан" else "нет"}")
            appendLine("Распознавание речи доступно: ${if (SpeechRecognizer.isRecognitionAvailable(this@DiagnosticsActivity)) "да" else "нет"}")
            appendLine("Open Wi-Fi настройка: ${if (Prefs.openWifiOn(this@DiagnosticsActivity)) "включена" else "выключена"}")
            appendLine("Автоответчик: ${if (Prefs.autoReply(this@DiagnosticsActivity)) "включён" else "выключен"}")
            appendLine("School Mode: ${if (Prefs.schoolEnabled(this@DiagnosticsActivity)) "включён" else "выключен"}")
            appendLine("Свободно во внутреннем хранилище: $storage MiB")
            appendLine("\nСэмпл сделан по запросу; фонового опроса нет. CPU %, температура CPU и расход батареи за период требуют профайлера/устройства.")
        }
        report.text = text
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
