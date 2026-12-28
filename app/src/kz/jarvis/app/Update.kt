package kz.jarvis.app

/**
 * Обновления приложения: разбор ответа GitHub Releases и сравнение версий.
 *
 * Здесь только чистая логика — сеть и установка APK живут в [Updater].
 * Файл не зависит от Android и покрыт scripts/test-logic.sh.
 */
object Update {

    /** Сведения о выпуске, которых достаточно для установки. */
    data class Release(
        val version: String,     // «3.1.0» — без префикса v
        val name: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String?,     // null, если к выпуску не приложен APK
        val apkSize: Long        // байт, 0 если неизвестно
    )

    /** «v3.1.0», «3.1», «3» → числовой список без хвостов. */
    fun numbers(version: String?): List<Int> {
        val raw = version.orEmpty().trim().removePrefix("v").removePrefix("V")
        return raw.split('.', '-', '+', ' ')
            .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
            .ifEmpty { listOf(0) }
    }

    /**
     * Ссылка в обход кэша GitHub raw.
     *
     * `raw.githubusercontent.com` отдаётся через CDN с `max-age=300`, и сразу
     * после выпуска там ещё старый `version.json` (или 404 на новый APK).
     * Лишний параметр делает URL уникальным, и CDN идёт к источнику.
     * Ссылки релизов (S3) и всё остальное не трогаем: там подпись в URL,
     * и любой добавленный параметр её ломает.
     */
    fun cacheBust(url: String, stamp: Long): String {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return url
        if (!url.contains("raw.githubusercontent.com")) return url
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}t=$stamp"
    }

    /** «v3.1.0» → «3.1.0». */
    fun versionOf(tag: String?): String =
        tag.orEmpty().trim().removePrefix("v").removePrefix("V").ifBlank { "0" }

    /** Свежее ли [remote] по сравнению с [local]; сравнение по числам, не по строкам. */
    fun isNewer(remote: String, local: String): Boolean {
        val r = numbers(remote)
        val l = numbers(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Имя файла для скачанного APK. */
    fun fileFor(version: String): String = "Jarvis-v${versionOf(version)}.apk"

    /**
     * Разбор ответа `https://api.github.com/repos/…/releases/latest`.
     * Своими руками, без библиотек: нужны только четыре поля и ссылка на APK.
     */
    fun parse(json: String?): Release? {
        val body = json.orEmpty()
        if (body.isBlank()) return null
        val tag = str(body, "tag_name") ?: return null
        val version = versionOf(tag)
        if (version == "0") return null
        val name = str(body, "name") ?: "Джарвис $version"
        val notes = str(body, "body").orEmpty()
        val pageUrl = str(body, "html_url").orEmpty()
        val assets = assetsSection(body)
        val apk = apkFrom(assets)
        return Release(
            version = version,
            name = name,
            notes = notes,
            pageUrl = pageUrl,
            apkUrl = apk?.first,
            apkSize = apk?.second ?: 0L
        )
    }

    /**
     * Разбор списка релизов (`/releases`): берём первый, к которому приложен APK.
     *
     * Список нужен потому, что `/releases/latest` игнорирует предварительные
     * выпуски: если APK приложен к prerelease, «последнего» релиза просто нет.
     */
    fun parseAny(json: String?): Release? {
        val body = json.orEmpty()
        if (body.isBlank()) return null
        val marks = Regex("\"tag_name\"").findAll(body).map { it.range.first }.toList()
        if (marks.isEmpty()) return parseSimple(body)
        var firstWithoutApk: Release? = null
        for ((i, mark) in marks.withIndex()) {
            val start = body.lastIndexOf('{', mark).coerceAtLeast(0)
            val end = if (i + 1 < marks.size) marks[i + 1] else body.length
            val release = parse(body.substring(start, end)) ?: continue
            if (release.apkUrl != null) return release
            if (firstWithoutApk == null) firstWithoutApk = release
        }
        return firstWithoutApk
    }

    /**
     * Разбор простого `version.json` из репозитория:
     * `{"version":"3.1.0","notes":"…","apk":"https://…/Jarvis-v3.1.0.apk","size":123}`.
     * Нужен, когда релизов на GitHub ещё нет, а обновлять уже хочется.
     */
    fun parseSimple(json: String?): Release? {
        val body = json.orEmpty()
        if (body.isBlank()) return null
        val version = versionOf(str(body, "version") ?: return null)
        if (version == "0") return null
        val apk = str(body, "apk")?.takeIf { it.endsWith(".apk", ignoreCase = true) }
        val size = longIn(body, "size") ?: 0L
        return Release(
            version = version,
            name = str(body, "name") ?: "Джарвис $version",
            notes = str(body, "notes").orEmpty(),
            pageUrl = str(body, "page").orEmpty(),
            apkUrl = apk,
            apkSize = size
        )
    }

    /** Первая пара «ссылка на .apk» + размер из раздела assets. */
    private fun apkFrom(assets: String): Pair<String, Long>? {
        var from = 0
        while (true) {
            val at = assets.indexOf("\"browser_download_url\"", from)
            if (at < 0) return null
            val url = str(assets, "browser_download_url", at) ?: return null
            if (url.endsWith(".apk", ignoreCase = true)) {
                // «size» в ответе GitHub стоит перед ссылкой — ищем внутри того же объекта
                val objStart = assets.lastIndexOf('{', at)
                val size = if (objStart >= 0) longIn(assets.substring(objStart, at), "size") else null
                return url to (size ?: 0L)
            }
            from = at + 1
        }
    }

    private fun assetsSection(json: String): String {
        val key = json.indexOf("\"assets\"")
        if (key < 0) return ""
        val open = json.indexOf('[', key)
        if (open < 0) return ""
        var depth = 0
        var i = open
        while (i < json.length) {
            when (json[i]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return json.substring(open, i + 1)
                }
            }
            i++
        }
        return json.substring(open)
    }

    private fun longIn(json: String, key: String): Long? {
        val k = json.indexOf("\"$key\"")
        if (k < 0) return null
        val colon = json.indexOf(':', k)
        if (colon < 0) return null
        var i = colon + 1
        while (i < json.length && json[i].isWhitespace()) i++
        val start = i
        while (i < json.length && json[i].isDigit()) i++
        if (i == start) return null
        return json.substring(start, i).toLongOrNull()
    }

    /** Строковое поле JSON с экранированием; [at] — позиция, с которой искать. */
    private fun str(json: String, key: String, at: Int = 0): String? {
        val k = "\"$key\""
        var i = json.indexOf(k, at)
        if (i < 0) return null
        i = json.indexOf(':', i + k.length)
        if (i < 0) return null
        i++
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        i++
        val sb = StringBuilder()
        while (i < json.length) {
            val ch = json[i]
            when {
                ch == '\\' -> {
                    val next = json.getOrNull(i + 1) ?: return sb.toString()
                    when (next) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'u' -> {
                            val hex = json.substring(i + 2, minOf(i + 6, json.length))
                            val code = hex.toIntOrNull(16)
                            if (code != null) sb.append(code.toChar())
                            i += 4
                        }
                        else -> sb.append(next)
                    }
                    i += 2
                }
                ch == '"' -> return sb.toString()
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString()
    }

    /** Краткое описание изменений для диалога и для голоса. */
    fun notesPreview(notes: String, max: Int = 320): String {
        val clean = notes.lineSequence()
            .map { it.trim().replace(Regex("^[-–—•*]+\\s*"), "") }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .replace(Regex("[#*`>]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isEmpty()) return "Что изменилось — на странице выпуска."
        return if (clean.length <= max) clean else clean.take(max).trimEnd() + "…"
    }

    /** Текст для озвучки: «Доступно обновление 3.1.0». */
    fun speech(r: Release?, local: String): String = when {
        r == null -> "Не понял ответ сервера обновлений, сэр."
        !isNewer(r.version, local) -> "У вас свежая версия $local, сэр. Обновляться не нужно."
        r.apkUrl == null -> "Вышла версия ${r.version}, но к ней не приложен APK. " +
            "Скачайте вручную со страницы выпуска."
        else -> "Доступно обновление ${r.version}, сэр. Скажите «обнови джарвиса», " +
            "и я скачаю и установлю."
    }
}
