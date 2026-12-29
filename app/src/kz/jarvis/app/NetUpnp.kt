package kz.jarvis.app

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * Глобальная сеть Джарвисов: сами открываем порт на роутере.
 *
 * Раньше «глобальное подключение» только показывало внешний адрес и честно
 * говорило «пробросьте порт руками». Теперь Джарвис просит роутер сделать это
 * сам — по стандарту UPnP IGD, который поддерживают почти все домашние
 * роутеры: находит шлюз в локальной сети (SSDP), читает его описание, и
 * добавляет проброс TCP-порта на этот телефон на 2 часа (потом продлевает).
 *
 * Чего нельзя: если в роутере UPnP выключен или оператор даёт «серый» IP —
 * снаружи достучаться невозможно. Тогда мы говорим это прямо, а не делаем
 * вид, что «глобально подключено».
 *
 * Разбор ответов роутера — чистые функции, поэтому файл в scripts/test-logic.sh
 * и покрыт тестами.
 */
object NetUpnp {

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val DEFAULT_LEASE = 7200

    /** Что вышло в последний раз — для экрана сети и журнала. */
    @Volatile
    var lastStatus: String = ""
        private set

    @Volatile
    var lastExternalIp: String = ""
        private set

    data class Result(
        val ok: Boolean,
        val message: String,
        val externalIp: String = "",
        val controlUrl: String = ""
    )

    /** Пробросить порт на роутере. Блокирующая: только из фонового потока. */
    fun open(port: Int, lanIp: String, leaseSec: Int = DEFAULT_LEASE): Result {
        if (port <= 0 || lanIp.isBlank()) return fail("Нет локального адреса для проброса, сэр.")
        val location = discover()
            ?: return fail(
                "Роутер не отвечает на UPnP. Включите UPnP в настройках роутера " +
                    "или пробросьте порт $port на $lanIp вручную."
            )
        val xml = fetch(location)
            ?: return fail("Роутер нашёлся, но описание не отдал: $location")
        val service = serviceTypeOf(xml)
            ?: return fail("Роутер не умеет пробрасывать порты по UPnP (нет WANIPConnection).")
        val control = controlUrlOf(xml, location)
            ?: return fail("В описании роутера нет адреса управления пробросом.")
        val body = soapAddMapping(service, port, lanIp, leaseSec)
        val (code, answer) = post(control, soapAction(service, "AddPortMapping"), body)
        if (code != 200 || answer.contains("<errorCode>")) {
            val err = errorCode(answer)
            val hint = when (err) {
                "718" -> " роутер занял порт другим устройством."
                "724" -> " этот порт уже проброшен на другое устройство."
                "725" -> " роутер принимает только постоянные пробросы (без срока)."
                "" -> ""
                else -> " код ошибки роутера $err."
            }
            return fail("Роутер отказал в пробросе порта $port.$hint")
        }
        val ext = externalIp(service, control)
        lastExternalIp = ext
        val text = if (ext.isNotBlank()) {
            "Порт $port открыт: снаружи этот телефон — $ext:$port."
        } else {
            "Порт $port открыт на роутере. Внешний адрес роутер не сообщил."
        }
        lastStatus = text
        return Result(true, text, ext, control)
    }

    /** Снять проброс (перед выключением сети или при смене порта). */
    fun close(port: Int): Boolean {
        val location = discover() ?: return false
        val xml = fetch(location) ?: return false
        val service = serviceTypeOf(xml) ?: return false
        val control = controlUrlOf(xml, location) ?: return false
        val (code, _) = post(
            control, soapAction(service, "DeletePortMapping"),
            soapDeleteMapping(service, port)
        )
        return code == 200
    }

    private fun externalIp(service: String, control: String): String {
        val (code, answer) = post(
            control, soapAction(service, "GetExternalIPAddress"),
            soapGetExternalIp(service)
        )
        if (code != 200) return ""
        return parseExternalIp(answer)
    }

    private fun fail(message: String): Result {
        lastStatus = message
        return Result(false, message)
    }

    private fun soapAction(service: String, action: String): String = "\"$service#$action\""

    // ------------------------------------------------------------ сеть

    /** Найти шлюз по SSDP: адрес его описания (LOCATION). */
    private fun discover(): String? {
        var socket: DatagramSocket? = null
        return try {
            val s = DatagramSocket()
            socket = s
            s.soTimeout = 1500
            s.broadcast = true
            val request =
                ("M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: $SSDP_ADDR:$SSDP_PORT\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n")
                    .toByteArray()
            s.send(
                DatagramPacket(
                    request, request.size, InetAddress.getByName(SSDP_ADDR), SSDP_PORT
                )
            )
            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + 2500
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    s.receive(packet)
                } catch (e: Exception) {
                    break
                }
                val reply = String(packet.data, 0, packet.length)
                val location = parseLocation(reply) ?: continue
                return location
            }
            null
        } catch (e: Exception) {
            null
        } finally {
            try { socket?.close() } catch (e: Exception) { }
        }
    }

    private fun fetch(location: String): String? = try {
        val conn = URL(location).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.setRequestProperty("User-Agent", "Jarvis-Android")
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader().use { it.readText().take(300_000) }
        } finally {
            try { conn.disconnect() } catch (e: Exception) { }
        }
    } catch (e: Exception) {
        null
    }

    /** POST запроса роутеру: (код ответа, тело). */
    private fun post(url: String, soapAction: String, body: String): Pair<Int, String> = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPAction", soapAction)
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            try { conn.disconnect() } catch (e: Exception) { }
        }
    } catch (e: Exception) {
        -1 to ""
    }

    // -------------------------------------------------- чистые функции

    /** Адрес описания из ответа SSDP. */
    fun parseLocation(reply: String): String? {
        for (line in reply.lineSequence()) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val name = line.substring(0, idx).trim().lowercase()
            if (name != "location") continue
            val value = line.substring(idx + 1).trim()
            if (value.startsWith("http://", true)) return value
        }
        return null
    }

    /** Служба проброса портов в описании роутера. */
    fun serviceTypeOf(xml: String): String? {
        for (candidate in listOf(
            "urn:schemas-upnp-org:service:WANIPConnection:1",
            "urn:schemas-upnp-org:service:WANIPConnection:2",
            "urn:schemas-upnp-org:service:WANPPPConnection:1"
        )) {
            if (xml.contains(candidate)) return candidate
        }
        return null
    }

    /**
     * Адрес управления пробросом: <controlURL> рядом с найденной службой,
     * относительно адреса описания.
     */
    fun controlUrlOf(xml: String, descriptionUrl: String): String? {
        val service = serviceTypeOf(xml) ?: return null
        val start = xml.indexOf(service)
        val tail = if (start >= 0) xml.substring(start) else xml
        val control = Regex("<controlURL>\\s*([^<]+?)\\s*</controlURL>")
            .find(tail)?.groupValues?.get(1) ?: return null
        return resolve(descriptionUrl, control)
    }

    /** Относительный адрес → полный (как это делает браузер). */
    fun resolve(base: String, path: String): String {
        if (path.startsWith("http://", true) || path.startsWith("https://", true)) return path
        val uri = try { java.net.URI(base) } catch (e: Exception) { return path }
        val prefix = "${uri.scheme}://${uri.host}" + if (uri.port > 0) ":${uri.port}" else ""
        if (path.startsWith("/")) return prefix + path
        val dir = uri.path.orEmpty().substringBeforeLast('/', "")
        return prefix + dir + "/" + path
    }

    /** Тело запроса «пробросить порт». */
    fun soapAddMapping(service: String, port: Int, lanIp: String, leaseSec: Int): String =
        """<?xml version="1.0"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body><u:AddPortMapping xmlns:u="$service">
<NewRemoteHost></NewRemoteHost>
<NewExternalPort>$port</NewExternalPort>
<NewProtocol>TCP</NewProtocol>
<NewInternalPort>$port</NewInternalPort>
<NewInternalClient>$lanIp</NewInternalClient>
<NewEnabled>1</NewEnabled>
<NewPortMappingDescription>Jarvis</NewPortMappingDescription>
<NewLeaseDuration>$leaseSec</NewLeaseDuration>
</u:AddPortMapping></s:Body></s:Envelope>"""

    fun soapDeleteMapping(service: String, port: Int): String =
        """<?xml version="1.0"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body><u:DeletePortMapping xmlns:u="$service">
<NewRemoteHost></NewRemoteHost>
<NewExternalPort>$port</NewExternalPort>
<NewProtocol>TCP</NewProtocol>
</u:DeletePortMapping></s:Body></s:Envelope>"""

    fun soapGetExternalIp(service: String): String =
        """<?xml version="1.0"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body><u:GetExternalIPAddress xmlns:u="$service"></u:GetExternalIPAddress></s:Body></s:Envelope>"""

    /** Внешний адрес из ответа роутера. */
    fun parseExternalIp(answer: String): String {
        val ip = Regex("<NewExternalIPAddress>\\s*([^<]+?)\\s*</NewExternalIPAddress>")
            .find(answer)?.groupValues?.get(1).orEmpty()
        return if (looksLikeIp(ip)) ip else ""
    }

    /** Код ошибки UPnP из ответа. */
    fun errorCode(answer: String): String =
        Regex("<errorCode>\\s*(\\d+)\\s*</errorCode>")
            .find(answer)?.groupValues?.get(1).orEmpty()

    /** Локальный адрес телефона в Wi-Fi — нужен для проброса. */
    fun lanAddress(): String? {
        return try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    val ip = addr.hostAddress ?: continue
                    if (addr is java.net.Inet4Address && isPrivateIp(ip)) return ip
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    /** Похоже ли на IPv4/IPv6, а не на «ошибку» вместо адреса. */
    fun looksLikeIp(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 45) return false
        if (!s.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' || it in 'A'..'F' }) {
            return false
        }
        return s.count { it == '.' } == 3 || s.contains(':')
    }

    /** Адрес из домашних диапазонов (значит, мы за роутером). */
    fun isPrivateIp(raw: String): Boolean {
        val parts = raw.trim().split(".")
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
}
