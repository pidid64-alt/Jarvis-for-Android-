package kz.jarvis.app

import java.net.Inet4Address

/**
 * Сеть Джарвисов через защищённый туннель — без проброса порта на роутере.
 *
 * Роутер трогать не обязательно: если на обоих телефонах поднят mesh-VPN
 * (Tailscale, WireGuard, ZeroTier — любая программа, дающая каждому телефону
 * адрес, доступный из любой сети), то Джарвису хватает этого адреса. Порт
 * роутера при этом остаётся закрытым, ничего пробрасывать не нужно.
 *
 * Почему не cloudflared: это программа для компьютера/сервера, в Android её
 * не запустить, и она даёт только HTTP(S)-туннель наружу, а не входящее
 * TCP-соединение для второго телефона. Mesh-VPN делает ровно то, что нужно, и
 * уже есть в Play Market. Шифрование у Джарвиса своё — AES-256-GCM поверх
 * канала, поэтому туннель только переносит байты.
 *
 * Здесь — чистая логика распознавания адресов (поэтому файл в тестах) и
 * единственный «системный» вызов: список адресов телефона.
 */
object NetTunnel {

    /** Откуда адрес. */
    enum class Kind { TUNNEL, LAN, OTHER }

    data class Item(val ifName: String, val ip: String, val kind: Kind)

    /** Диапазон Tailscale: 100.64.0.0/10 (CGNAT). */
    fun isTailscale(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return a == 100 && b in 64..127
    }

    /** Домашняя сеть — та же, что в [NetUpnp.isPrivateIp]. */
    fun isLan(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return when {
            a == 10 -> true
            a == 192 && b == 168 -> true
            a == 172 && b in 16..31 -> true
            else -> false
        }
    }

    /**
     * Что за интерфейс.
     *
     * Имя интерфейса важнее адреса: WireGuard и ZeroTier часто выдают обычные
     * 10.x, и по адресу их не отличить от домашней сети.
     */
    fun kindOf(ifName: String, ip: String): Kind {
        val n = ifName.lowercase()
        if (n.startsWith("tailscale") || n.startsWith("zt") || n.startsWith("wg") ||
            n.startsWith("tun") || n.startsWith("tap") || n.startsWith("ppp") ||
            n.startsWith("vpn")
        ) return Kind.TUNNEL
        if (isTailscale(ip)) return Kind.TUNNEL
        if (isLan(ip)) return Kind.LAN
        return Kind.OTHER
    }

    /** Человеческое имя туннеля по интерфейсу. */
    fun label(ifName: String): String {
        val n = ifName.lowercase()
        return when {
            n.startsWith("tailscale") -> "Tailscale"
            n.startsWith("zt") -> "ZeroTier"
            n.startsWith("wg") -> "WireGuard"
            n.startsWith("tun") || n.startsWith("tap") -> "VPN"
            else -> "туннель"
        }
    }

    /**
     * Лучший адрес для приглашения: сначала туннель (работает из любой сети),
     * потом домашняя сеть, потом всё остальное.
     */
    fun best(items: List<Item>): Item? =
        items.firstOrNull { it.kind == Kind.TUNNEL }
            ?: items.firstOrNull { it.kind == Kind.LAN }
            ?: items.firstOrNull()

    /** Адреса телефона, включая туннельные. */
    fun addresses(): List<Item> {
        val out = ArrayList<Item>()
        try {
            for (nif in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.orEmpty()
                for (addr in java.util.Collections.list(nif.inetAddresses)) {
                    if (addr !is Inet4Address) continue
                    val ip = addr.hostAddress ?: continue
                    if (addr.isLoopbackAddress || ip.startsWith("169.254.")) continue
                    out.add(Item(name, ip, kindOf(name, ip)))
                }
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }

    /** Есть ли уже туннель на этом телефоне. */
    fun current(): Item? = addresses().firstOrNull { it.kind == Kind.TUNNEL }

    /** Что сказать про туннель: есть он или нет. */
    fun speech(): String {
        val t = current() ?: return "Туннеля не вижу, сэр. Поставьте Tailscale на оба телефона — " +
            "и сети Джарвисов не понадобится ни проброс порта, ни UPnP."
        return "Вижу ${label(t.ifName)}: адрес ${t.ip}. Подключение пойдёт через него — " +
            "роутер трогать не нужно, работает из любой сети."
    }

    /** Как это устроить — коротко и без обещаний «само». */
    fun explain(): String =
        "Роутер трогать не обязательно. Поставьте на оба телефона mesh-VPN (Tailscale — " +
            "проще всего, есть в Play Market), войдите в один аккаунт — и у каждого телефона " +
            "появится адрес вида 100.x.y.z, доступный из любой сети. Джарвис сам найдёт этот " +
            "адрес и положит его в приглашение: порт роутера останется закрытым, UPnP не " +
            "нужен. Шифрование то же — AES-256-GCM поверх туннеля. " +
            "cloudflared для этого не подходит: это программа для компьютера и она даёт " +
            "только HTTP-туннель наружу, а нам нужно входящее соединение между телефонами."

    /** Ссылка на Tailscale в Play Market. */
    const val TAILSCALE_MARKET = "market://details?id=com.tailscale.ipn"
    const val TAILSCALE_WEB = "https://tailscale.com/download/android"
}
