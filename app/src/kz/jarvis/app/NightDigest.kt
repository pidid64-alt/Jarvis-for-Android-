package kz.jarvis.app

import android.content.Context
import android.provider.Settings
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Date
import java.text.SimpleDateFormat
import java.util.Locale

/** Краткий локальный журнал уведомлений для утренней сводки (последняя ночь). */
object NightDigest {
    private const val PREFS = "jarvis_night_digest"

    fun hasNotificationAccess(context: Context): Boolean = try {
        Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            .orEmpty().split(':').any { it.contains(context.packageName) && it.contains("AutoReplyService") }
    } catch (_: Exception) { false }
    private const val KEY_ITEMS = "items"
    private const val MAX_ITEMS = 250

    @Synchronized fun record(context: Context, sbn: StatusBarNotification) {
        if (sbn.isOngoing || sbn.packageName == context.packageName) return
        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence("android.bigText")
            ?: extras.getCharSequence("android.text"))?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString(KEY_ITEMS, "[]")) } catch (_: Exception) { JSONArray() }
        val now = System.currentTimeMillis()
        val fresh = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (now - item.optLong("at") < 36 * 60 * 60 * 1000L) fresh.put(item)
        }
        fresh.put(JSONObject().put("at", now).put("pkg", sbn.packageName)
            .put("title", title.take(100)).put("text", text.take(180)))
        while (fresh.length() > MAX_ITEMS) {
            val trimmed = JSONArray()
            for (i in 1 until fresh.length()) trimmed.put(fresh.getJSONObject(i))
            prefs.edit().putString(KEY_ITEMS, trimmed.toString()).apply()
            return
        }
        prefs.edit().putString(KEY_ITEMS, fresh.toString()).apply()
    }

    fun overnight(context: Context, now: Long = System.currentTimeMillis()): List<String> {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        if (cal.get(Calendar.HOUR_OF_DAY) < 7) cal.add(Calendar.DAY_OF_YEAR, -1)
        cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 40)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        val items = try {
            JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ITEMS, "[]"))
        } catch (_: Exception) { JSONArray() }
        val lines = ArrayList<String>()
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val at = item.optLong("at")
            if (at !in start..now) continue
            val pkg = item.optString("pkg")
            val app = try {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                context.packageManager.getApplicationLabel(info).toString()
            } catch (_: Exception) { pkg }
            val title = item.optString("title").ifBlank { app }
            val text = item.optString("text")
            lines.add("${fmt.format(Date(at))}: $app — $title${if (text.isNotBlank() && text != title) ": $text" else ""}")
        }
        return lines
    }
}
