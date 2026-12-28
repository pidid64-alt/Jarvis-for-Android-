package kz.jarvis.app

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * «Глобальное подключение»: адрес этого телефона, видимый из интернета.
 *
 * Честно о границах: своего сервера-посредника у Джарвиса нет, поэтому
 * соединение из интернета возможно только если до телефона можно достучаться
 * снаружи — то есть на роутере проброшен порт (или у оператора «белый» IP, или
 * обе стороны в одном VPN). Мы не обещаем «работает везде»: показываем
 * реальный внешний адрес и говорим, что с ним делать.
 *
 * Внешний адрес узнаём у публичных сервисов, которые отдают его в ответ на
 * обычный GET — ничего, кроме самого факта подключения, мы не отправляем.
 */
object NetGlobal {

    private const val TTL_MS = 10 * 60_000L

    private val sources = listOf(
        "https://api.ipify.org",
        "https://ifconfig.me/ip",
        "https://checkip.amazonaws.com"
    )

    @Volatile
    private var cached: String = ""

    @Volatile
    private var cachedAt: Long = 0L

    /** Последний известный внешний адрес (может быть пустым). */
    fun cachedIp(): String = cached

    fun cachedPort(c: Context): Int = Prefs.netPort(c)

    /** Адрес вида «1.2.3.4:47811» для приглашения; пусто — не узнали. */
    fun address(c: Context): String {
        val ip = cached
        return if (ip.isBlank()) "" else "$ip:${Prefs.netPort(c)}"
    }

    /** Обновить внешний адрес. Только из фонового потока. */
    fun refresh(c: Context, force: Boolean = false): String {
        val fresh = System.currentTimeMillis() - cachedAt < TTL_MS && cached.isNotBlank()
        if (fresh && !force) return cached
        for (src in sources) {
            val ip = fetch(src)?.trim()?.takeIf { looksLikeIp(it) } ?: continue
            cached = ip
            cachedAt = System.currentTimeMillis()
            return ip
        }
        return cached
    }

    /** Похоже ли на IPv4/IPv6 адрес, а не на страницу с ошибкой. */
    fun looksLikeIp(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 45) return false
        if (!s.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' || it in 'A'..'F' }) return false
        return s.count { it == '.' } == 3 || s.contains(':')
    }

    /**
     * Честное объяснение, что нужно, чтобы соединение из интернета заработало.
     */
    fun explain(c: Context): String {
        val addr = address(c)
        val where = if (addr.isBlank()) "внешний адрес пока не узнан" else "внешний адрес $addr"
        return "Глобальное подключение ($where). Нужно одно из трёх: проброс порта " +
            "${Prefs.netPort(c)} на роутере на этот телефон, «белый» IP от оператора " +
            "или общий VPN у обоих телефонов. Если оператор даёт «серый» IP, снаружи " +
            "достучаться нельзя — это ограничение сети, а не Джарвиса."
    }

    private fun fetch(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", "Jarvis-Android")
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader().use { it.readText() }.take(200)
        } finally {
            try { conn.disconnect() } catch (e: Exception) { }
        }
    } catch (e: Exception) {
        null
    }
}
