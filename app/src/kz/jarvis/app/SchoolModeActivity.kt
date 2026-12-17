package kz.jarvis.app

import android.app.Activity
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Future

/** User-started School Mode capture and direct Gemini Vision request. No gallery watcher or background upload. */
class SchoolModeActivity : Activity() {
    companion object {
        private const val PREF_HISTORY = "jarvis_school_history"
        private const val KEY_HISTORY = "entries"
        private const val MAX_HISTORY = 30
        private const val MAX_JPEG_BYTES = 6 * 1024 * 1024
        private const val MAX_SIDE = 1600
        private const val SCHOOL_PROMPT = """Внимательно изучи прикреплённое изображение.

Если на нём учебное задание, определи предмет и тему, распознай условие и помоги разобраться в решении.
Объясняй материал понятными последовательными шагами.
Если заданий несколько, рассматривай их по порядку.
Если это математическое задание, покажи необходимые формулы, вычисления и объяснение результата.
Если это текстовое упражнение, объясни, что требуется сделать, и помоги сформулировать ответ.
Если на изображении схема, таблица или график, разъясни их содержание.
Не выдумывай текст, который невозможно прочитать. Если изображение неразборчивое, попроси сделать более качественную фотографию.
Отвечай на русском языке по умолчанию.
Главная задача — помочь пользователю понять учебный материал, а не просто выдавать ответы без объяснений.
Для экзаменов и контрольных работ не подменяй самостоятельное выполнение готовыми ответами: помогай понять тему и самостоятельно разобраться в задании."""
    }

    private lateinit var status: TextView
    private lateinit var enabledSwitch: Switch
    private lateinit var uploadSwitch: Switch
    private lateinit var voiceSwitch: Switch
    private lateinit var historySwitch: Switch
    private lateinit var startButton: Button
    private lateinit var endButton: Button
    private lateinit var modelField: EditText
    private lateinit var zoneField: EditText
    private lateinit var cancelButton: Button
    private lateinit var retryButton: Button
    private var lastImageJpeg: ByteArray? = null
    private var imageUri: Uri? = null
    private var activeRequest: Future<*>? = null
    private var requestGeneration = 0
    private var tts: TtsController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        loadState()
        tts = TtsController(this, {})
    }

    override fun onDestroy() {
        activeRequest?.cancel(true)
        activeRequest = null
        lastImageJpeg = null
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            setBackgroundColor(0xFF05070D.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        content.addView(label("J.A.R.V.I.S.  /  SCHOOL MODE", 23, 0xFF33D6FF.toInt(), true))
        content.addView(label("Фото передаётся в Google Gemini только после включения режима, явного разрешения Auto Upload и съёмки кнопкой ниже. JARVIS не сканирует галерею.", 14, 0xFFE6F1FF.toInt()))
        enabledSwitch = toggle("School Mode", "Разрешить обработку по расписанию")
        uploadSwitch = toggle("Auto Upload", "Явно разрешить отправку выбранного снимка в Gemini")
        voiceSwitch = toggle("Voice Response", "Озвучивать полученный ответ")
        historySwitch = toggle("Photo History", "Сохранять текст ответа и метаданные локально; изображение в историю не копируется")
        content.addView(enabledSwitch)
        content.addView(uploadSwitch)
        content.addView(voiceSwitch)
        content.addView(historySwitch)

        startButton = button("")
        endButton = button("")
        content.addView(label("Расписание · понедельник–пятница", 14, 0xFF8FA8C0.toInt()))
        zoneField = EditText(this).apply {
            setSingleLine(true)
            setTextColor(0xFFE6F1FF.toInt())
            setHintTextColor(0xFF8FA8C0.toInt())
            hint = "Часовой пояс, например Asia/Almaty"
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        content.addView(zoneField)
        content.addView(startButton)
        content.addView(endButton)
        startButton.setOnClickListener { chooseTime(true) }
        endButton.setOnClickListener { chooseTime(false) }

        modelField = EditText(this).apply {
            setSingleLine(true)
            setTextColor(0xFFE6F1FF.toInt())
            setHintTextColor(0xFF8FA8C0.toInt())
            hint = "Модель Gemini"
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        content.addView(label("Gemini model", 14, 0xFF8FA8C0.toInt()))
        content.addView(modelField)
        content.addView(label("API key задаётся в Настройки → Провайдер ИИ → Google Gemini. Ключ хранится зашифрованным Android Keystore.", 13, 0xFF8FA8C0.toInt()))

        status = label("School Mode готов к съёмке", 15, 0xFF7FE9FF.toInt(), true)
        status.setPadding(0, dp(18), 0, dp(12))
        content.addView(status)
        val capture = button("СФОТОГРАФИРОВАТЬ И ПРОАНАЛИЗИРОВАТЬ")
        capture.setOnClickListener { launchCamera() }
        content.addView(capture)
        cancelButton = button("ОТМЕНИТЬ ОБРАБОТКУ").apply { visibility = View.GONE }
        cancelButton.setOnClickListener {
            requestGeneration++
            activeRequest?.cancel(true)
            activeRequest = null
            lastImageJpeg = null
            retryButton.visibility = View.GONE
            cancelButton.visibility = View.GONE
            showStatus("PROCESS CANCELLED · Отправка отменена; проверьте статус запроса в Gemini, если сеть уже приняла его")
        }
        content.addView(cancelButton)
        retryButton = button("ПОВТОРИТЬ ОТПРАВКУ") .apply { visibility = View.GONE }
        retryButton.setOnClickListener {
            val jpeg = lastImageJpeg
            if (jpeg == null) showStatus("Нет снимка для повторной отправки")
            else if (!SchoolSchedule.isActive(Instant.now(), Prefs.schoolZone(this), Prefs.schoolStart(this), Prefs.schoolEnd(this))) {
                showStatus("CHECKING SCHEDULE · Повтор разрешён только в активное время")
            } else if (!Prefs.schoolEnabled(this) || !Prefs.schoolAutoUpload(this)) {
                showStatus("School Mode или Auto Upload выключен")
            } else submitToGemini(jpeg)
        }
        content.addView(retryButton)
        val history = button("ПОКАЗАТЬ ИСТОРИЮ")
        history.setOnClickListener { showHistory() }
        content.addView(history)
        val clear = button("ОЧИСТИТЬ ИСТОРИЮ")
        clear.setOnClickListener {
            getSharedPreferences(PREF_HISTORY, MODE_PRIVATE).edit().remove(KEY_HISTORY).apply()
            showStatus("История удалена")
        }
        content.addView(clear)
        val save = button("СОХРАНИТЬ НАСТРОЙКИ")
        save.setOnClickListener { saveState(); Toast.makeText(this, "Настройки сохранены", Toast.LENGTH_SHORT).show() }
        root.addView(save, LinearLayout.LayoutParams(-1, dp(52)))
        enabledSwitch.setOnCheckedChangeListener { _, _ -> saveState() }
        uploadSwitch.setOnCheckedChangeListener { _, _ -> saveState() }
        voiceSwitch.setOnCheckedChangeListener { _, _ -> saveState() }
        historySwitch.setOnCheckedChangeListener { _, _ -> saveState() }
    }

    private fun loadState() {
        enabledSwitch.isChecked = Prefs.schoolEnabled(this)
        uploadSwitch.isChecked = Prefs.schoolAutoUpload(this)
        voiceSwitch.isChecked = Prefs.schoolVoiceResponse(this)
        historySwitch.isChecked = Prefs.schoolHistory(this)
        startButton.text = "Начало: ${SchoolSchedule.formatTime(Prefs.schoolStart(this))}"
        endButton.text = "Окончание: ${SchoolSchedule.formatTime(Prefs.schoolEnd(this))}"
        zoneField.setText(Prefs.schoolZone(this))
        val gemini = Providers.byId("gemini")
        modelField.setText(Prefs.model(this, gemini))
        showStatus(if (enabledSwitch.isChecked) "SCHOOL MODE ACTIVE · ${scheduleDescription()}" else "School Mode выключен")
    }

    private fun saveState() {
        Prefs.setSchoolEnabled(this, enabledSwitch.isChecked)
        Prefs.setSchoolAutoUpload(this, uploadSwitch.isChecked)
        Prefs.setSchoolVoiceResponse(this, voiceSwitch.isChecked)
        Prefs.setSchoolHistory(this, historySwitch.isChecked)
        Prefs.setSchoolZone(this, zoneField.text.toString().trim())
        zoneField.setText(Prefs.schoolZone(this))
        val model = modelField.text.toString().trim()
        if (model.isNotEmpty()) Prefs.setModel(this, model, Providers.byId("gemini"))
    }

    private fun chooseTime(start: Boolean) {
        val minute = if (start) Prefs.schoolStart(this) else Prefs.schoolEnd(this)
        TimePickerDialog(this, { _, hour, minuteOfHour ->
            val selected = hour * 60 + minuteOfHour
            if (start) Prefs.setSchoolStart(this, selected) else Prefs.setSchoolEnd(this, selected)
            if (Prefs.schoolStart(this) >= Prefs.schoolEnd(this)) {
                if (start) Prefs.setSchoolEnd(this, (selected + 60).coerceAtMost(1440))
                else Prefs.setSchoolStart(this, (selected - 60).coerceAtLeast(0))
            }
            startButton.text = "Начало: ${SchoolSchedule.formatTime(Prefs.schoolStart(this))}"
            endButton.text = "Окончание: ${SchoolSchedule.formatTime(Prefs.schoolEnd(this))}"
        }, minute / 60, minute % 60, true).show()
    }

    private fun launchCamera() {
        saveState()
        if (!enabledSwitch.isChecked) return showStatus("School Mode выключен")
        if (!uploadSwitch.isChecked) return showStatus("Auto Upload выключен — снимок не отправлен")
        if (!SchoolSchedule.isActive(Instant.now(), Prefs.schoolZone(this), Prefs.schoolStart(this), Prefs.schoolEnd(this))) {
            return showStatus("CHECKING SCHEDULE · Сейчас вне активного времени; отправки не будет")
        }
        val gemini = Providers.byId("gemini")
        if (Prefs.apiKey(this, gemini).isBlank()) return showStatus("Сначала добавьте Gemini API key в настройках")
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "JARVIS-school-${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/JARVIS School")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = runCatching {
            contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return showStatus("Не удалось подготовить место для снимка")
        imageUri = uri
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            clipData = ClipData.newUri(contentResolver, "JARVIS School photo", uri)
        }
        if (intent.resolveActivity(packageManager) == null) {
            contentResolver.delete(uri, null, null)
            imageUri = null
            return showStatus("Камера не найдена")
        }
        showStatus("PHOTO DETECTED · Откройте камеру и сделайте снимок")
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 71)
    }

    @Deprecated("Camera intent result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 71) return
        val uri = imageUri ?: return
        if (resultCode != RESULT_OK) {
            contentResolver.delete(uri, null, null)
            imageUri = null
            return showStatus("PROCESS CANCELLED · Съёмка отменена")
        }
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { contentResolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null) }
        }
        showStatus("PHOTO DETECTED · CHECKING SCHEDULE")
        if (!Prefs.schoolEnabled(this) || !Prefs.schoolAutoUpload(this) ||
            !SchoolSchedule.isActive(Instant.now(), Prefs.schoolZone(this), Prefs.schoolStart(this), Prefs.schoolEnd(this))) {
            imageUri = null
            return showStatus("CHECKING SCHEDULE · Снимок оставлен на устройстве, не отправлен")
        }
        showStatus("UPLOADING TO GEMINI · Подготовка фотографии")
        val jpeg = runCatching { readScaledJpeg(uri) }.getOrElse {
            imageUri = null
            return showStatus("UPLOAD FAILED · Не удалось прочитать/сжать фотографию")
        }
        lastImageJpeg = jpeg
        submitToGemini(jpeg)
    }

    private fun submitToGemini(jpeg: ByteArray) {
        val gemini = Providers.byId("gemini")
        val key = Prefs.apiKey(this, gemini)
        val model = Prefs.model(this, gemini)
        if (key.isBlank()) return showStatus("Добавьте Gemini API key в настройках")
        showStatus("UPLOADING TO GEMINI · $model")
        retryButton.visibility = View.GONE
        val generation = ++requestGeneration
        cancelButton.visibility = View.VISIBLE
        activeRequest = runCatching {
            GeminiClient.analyzeImageAsync(key, model, Prefs.baseUrl(this, gemini), jpeg, SCHOOL_PROMPT) { answer ->
                runOnUiThread {
                    if (generation != requestGeneration || isFinishing) return@runOnUiThread
                    cancelButton.visibility = View.GONE
                    activeRequest = null
                    val failed = answer.startsWith("UPLOAD FAILED:")
                    showStatus(if (failed) answer else "RESPONSE RECEIVED · $model\n\n$answer")
                    retryButton.visibility = if (failed) View.VISIBLE else View.GONE
                    if (Prefs.schoolHistory(this)) saveHistory(model, answer, failed)
                    if (!failed && Prefs.schoolVoiceResponse(this)) tts?.speak(answer)
                }
            }
        }.getOrElse {
            cancelButton.visibility = View.GONE
            retryButton.visibility = View.VISIBLE
            showStatus("UPLOAD FAILED · ${it.message ?: "ошибка запроса"}")
            null
        }
    }

    private fun readScaledJpeg(uri: Uri): ByteArray {
        val source = contentResolver.openInputStream(uri) ?: error("Фото недоступно")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Неверное изображение" }
        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE * 2 || bounds.outHeight / sample > MAX_SIDE * 2) sample *= 2
        val bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Не удалось декодировать фото")
        val scaled = if (bitmap.width > MAX_SIDE || bitmap.height > MAX_SIDE) {
            val factor = minOf(MAX_SIDE.toFloat() / bitmap.width, MAX_SIDE.toFloat() / bitmap.height)
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).toInt(), (bitmap.height * factor).toInt(), true)
                .also { if (it !== bitmap) bitmap.recycle() }
        } else bitmap
        try {
            var quality = 84
            var bytes: ByteArray
            do {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                bytes = out.toByteArray()
                quality -= 10
            } while (bytes.size > MAX_JPEG_BYTES && quality >= 44)
            require(bytes.size <= MAX_JPEG_BYTES) { "Фото не удалось уменьшить до 6 МБ" }
            return bytes
        } finally {
            scaled.recycle()
        }
    }

    private fun saveHistory(model: String, answer: String, failed: Boolean) {
        val prefs = getSharedPreferences(PREF_HISTORY, MODE_PRIVATE)
        val old = runCatching { JSONArray(prefs.getString(KEY_HISTORY, "[]")) }.getOrDefault(JSONArray())
        val updated = JSONArray().put(JSONObject()
            .put("time", System.currentTimeMillis())
            .put("model", model)
            .put("status", if (failed) "UPLOAD FAILED" else "RESPONSE RECEIVED")
            .put("answer", answer.take(4000)))
        for (i in 0 until minOf(old.length(), MAX_HISTORY - 1)) updated.put(old.optJSONObject(i))
        val encrypted = Prefs.encryptLocalData(updated.toString()) ?: return showStatus(
            "История не сохранена: Android Keystore недоступен"
        )
        prefs.edit().putString(KEY_HISTORY, encrypted).apply()
    }

    private fun showHistory() {
        val records = runCatching {
            val encrypted = getSharedPreferences(PREF_HISTORY, MODE_PRIVATE).getString(KEY_HISTORY, "").orEmpty()
            JSONArray(Prefs.decryptLocalData(encrypted))
        }.getOrDefault(JSONArray())
        if (records.length() == 0) return showStatus("История пуста или отключена")
        val text = buildString {
            for (i in 0 until records.length()) {
                val row = records.optJSONObject(i) ?: continue
                val time = Instant.ofEpochMilli(row.optLong("time")).atZone(ZoneId.of(Prefs.schoolZone(this@SchoolModeActivity)))
                    .format(DateTimeFormatter.ofPattern("dd.MM HH:mm", Locale.getDefault()))
                append(time).append(" · ").append(row.optString("model")).append(" · ")
                    .append(row.optString("status")).append("\n")
                    .append(row.optString("answer").take(700)).append("\n\n")
            }
        }
        android.app.AlertDialog.Builder(this).setTitle("School Mode · история")
            .setMessage(text).setPositiveButton("Закрыть", null).show()
    }

    private fun scheduleDescription() = "${SchoolSchedule.formatTime(Prefs.schoolStart(this))}–${SchoolSchedule.formatTime(Prefs.schoolEnd(this))} · ${Prefs.schoolZone(this)}"

    private fun showStatus(text: String) {
        status.text = text
        status.contentDescription = text
    }

    private fun toggle(title: String, subtitle: String) = Switch(this).apply {
        text = "$title\n$subtitle"
        setTextColor(0xFFE6F1FF.toInt())
        textSize = 14f
        setPadding(0, dp(12), 0, dp(12))
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
        setPadding(0, dp(10), 0, dp(8))
    }

    private fun button(text: String) = Button(this).apply {
        this.text = text
        setTextColor(0xFF7FE9FF.toInt())
        gravity = Gravity.CENTER
        backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF0B1524.toInt())
        layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(8) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
