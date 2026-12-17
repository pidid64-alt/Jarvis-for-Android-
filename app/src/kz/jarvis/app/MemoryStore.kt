package kz.jarvis.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Explicit, encrypted user memory. No conversation is persisted implicitly. */
object MemoryStore {
    data class Entry(val id: String, val text: String, val createdAt: Long)

    private const val PREFS = "jarvis_memory"
    private const val KEY_DATA = "encrypted_entries_v1"
    private const val MAX_ENTRIES = 100
    private const val MAX_TEXT = 800
    private val lock = Any()

    fun entries(context: Context): List<Entry> = synchronized(lock) { read(context) }

    fun add(context: Context, text: String): Boolean = synchronized(lock) {
        if (!Prefs.memoryEnabled(context)) return false
        val clean = text.trim().replace(Regex("\\s+"), " ").take(MAX_TEXT)
        if (clean.isBlank()) return false
        val next = (read(context) + Entry(UUID.randomUUID().toString(), clean, System.currentTimeMillis()))
            .takeLast(MAX_ENTRIES)
        write(context, next)
    }

    fun search(context: Context, query: String): List<Entry> {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.length > 1 }.distinct()
        val all = entries(context)
        if (terms.isEmpty()) return all
        return all.filter { entry ->
            val value = entry.text.lowercase()
            terms.any { term -> value.contains(term) }
        }
    }

    fun delete(context: Context, id: String): Boolean = synchronized(lock) {
        write(context, read(context).filterNot { it.id == id })
    }

    fun clear(context: Context) = synchronized(lock) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_DATA).apply()
    }

    private fun read(context: Context): List<Entry> {
        val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DATA, "").orEmpty()
        if (encrypted.isBlank()) return emptyList()
        val plain = Prefs.decryptLocalData(encrypted)
        if (plain.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(plain)
            (0 until array.length()).mapNotNull { index ->
                val row = array.optJSONObject(index) ?: return@mapNotNull null
                val id = row.optString("id")
                val text = row.optString("text").take(MAX_TEXT)
                if (id.isBlank() || text.isBlank()) null
                else Entry(id, text, row.optLong("createdAt"))
            }.takeLast(MAX_ENTRIES)
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, entries: List<Entry>): Boolean {
        val array = JSONArray()
        entries.takeLast(MAX_ENTRIES).forEach { entry ->
            array.put(JSONObject()
                .put("id", entry.id)
                .put("text", entry.text.take(MAX_TEXT))
                .put("createdAt", entry.createdAt))
        }
        val encrypted = Prefs.encryptLocalData(array.toString()) ?: return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_DATA, encrypted).apply()
        return true
    }
}
