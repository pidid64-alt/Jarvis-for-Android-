package kz.jarvis.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Encrypted, bounded School Mode response history shared by foreground and external-camera flows. */
object SchoolHistoryStore {
    private const val PREFS = "jarvis_school_history"
    private const val KEY_HISTORY = "entries"
    private const val MAX_HISTORY = 30

    fun add(context: Context, model: String, answer: String, failed: Boolean): Boolean {
        if (!Prefs.schoolHistory(context)) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = readArray(prefs.getString(KEY_HISTORY, "").orEmpty())
        val updated = JSONArray().put(JSONObject()
            .put("time", System.currentTimeMillis())
            .put("model", model.take(120))
            .put("status", if (failed) "UPLOAD FAILED" else "RESPONSE RECEIVED")
            .put("answer", answer.take(4000)))
        for (i in 0 until minOf(old.length(), MAX_HISTORY - 1)) updated.put(old.optJSONObject(i))
        val encrypted = Prefs.encryptLocalData(updated.toString()) ?: return false
        prefs.edit().putString(KEY_HISTORY, encrypted).apply()
        return true
    }

    fun records(context: Context): List<JSONObject> {
        if (!Prefs.schoolHistory(context)) return emptyList()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encrypted = prefs.getString(KEY_HISTORY, "").orEmpty()
        val array = readArray(Prefs.decryptLocalData(encrypted))
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_HISTORY).apply()
    }

    private fun readArray(json: String): JSONArray = runCatching { JSONArray(json) }.getOrDefault(JSONArray())
}
