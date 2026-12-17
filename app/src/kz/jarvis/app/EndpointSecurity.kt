package kz.jarvis.app

import java.net.URL

/** Refuse cloud credentials and malformed endpoints over cleartext transport. */
object EndpointSecurity {
    fun validate(url: URL, allowUnauthenticatedLoopbackHttp: Boolean = false) {
        require(url.host.isNotBlank() && url.toURI().userInfo == null) { "Адрес сервера некорректен." }
        if (url.protocol.equals("https", ignoreCase = true)) return
        val host = url.host.lowercase().removePrefix("[").removeSuffix("]")
        val isLoopback = host == "localhost" || host == "127.0.0.1"
        require(
            allowUnauthenticatedLoopbackHttp &&
                url.protocol.equals("http", ignoreCase = true) && isLoopback
        ) {
            "Небезопасный адрес: API-запросы должны использовать HTTPS. HTTP разрешён только для локального Ollama без API-ключа."
        }
    }
}
