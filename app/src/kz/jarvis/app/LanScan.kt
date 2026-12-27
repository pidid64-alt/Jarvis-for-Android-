package kz.jarvis.app

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * Поиск своих устройств в локальной сети.
 *
 * Зачем: сопряжение запоминается, но адрес в Wi‑Fi — нет. Роутер после
 * перезагрузки выдаёт телефонам другие IP, и сохранённый адрес перестаёт
 * отвечать: «подключён один раз, а потом сам не подключается». Поэтому, если
 * переподключение не удалось, а адрес сети изменился, служба один раз обходит
 * подсеть и стучится в порт Джарвиса — свой узел узнаётся по рукопожатию
 * (ключ пары), чужие отсеиваются.
 *
 * Класс не зависит от Android: его покрывает scripts/test-logic.sh.
 */
object LanScan {

    /**
     * Адреса этого устройства в локальных сетях (Wi‑Fi, точка доступа).
     * Мобильный интернет сюда не попадает: там нет соседей в подсети.
     */
    fun localAddresses(): List<String> {
        val out = mutableListOf<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement() ?: continue
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses ?: continue
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address) continue
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (isPrivate(host) && !out.contains(host)) out.add(host)
                }
            }
        } catch (e: Exception) {
            return out
        }
        return out
    }

    /** Приватные диапазоны: 10/8, 172.16/12, 192.168/16, 169.254/16. */
    fun isPrivate(ip: String): Boolean {
        val parts = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        val (a, b) = parts
        return when {
            a == 10 -> true
            a == 192 && b == 168 -> true
            a == 172 && b in 16..31 -> true
            a == 169 && b == 254 -> true
            else -> false
        }
    }

    /**
     * Все адреса подсети /24 для этого IP, кроме самого устройства.
     * Сканировать /24 достаточно: домашние и гостевые сети почти всегда такие,
     * а полный обход /16 — это 65 тысяч попыток и севшая батарея.
     */
    fun hostsFor(ip: String): List<String> {
        val p = ip.split('.')
        if (p.size != 4) return emptyList()
        val head = "${p[0]}.${p[1]}.${p[2]}"
        val self = p[3]
        return (1..254).map { "$head.$it" }.filter { it.substringAfterLast('.') != self }
    }

    /** Кандидаты для обхода: все /24 наших сетей без дублей. */
    fun candidates(): List<String> = try {
        localAddresses().flatMap { hostsFor(it) }.distinct()
    } catch (e: Exception) {
        emptyList()
    }

    /** Быстрая проверка: отвечает ли кто-то на этом адресе и порту. */
    fun portOpen(host: String, port: Int, timeoutMs: Int = 350): Boolean = try {
        Socket().use { s ->
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    } catch (e: Exception) {
        false
    }
}
