package kz.jarvis.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Система обновлений: проверка выпусков на GitHub, скачивание APK и установка.
 *
 * Никаких аккаунтов и SDK: только публичный `releases/latest` вашего репозитория.
 * Если интернета нет или репозиторий ещё без релизов — честно говорим об этом,
 * приложение продолжает работать как обычно.
 */
object Updater {

    /** Репозиторий, из которого берутся обновления. */
    const val REPO = "pidid64-alt/Jarvis-for-Android-"
    const val API = "https://api.github.com/repos/$REPO/releases/latest"

    /** Список релизов: в отличие от `/latest` видит и предварительные выпуски. */
    const val API_LIST = "https://api.github.com/repos/$REPO/releases?per_page=10"

    /** Запасной вариант: обычный JSON в репозитории (когда релизов ещё нет). */
    const val FALLBACK = "https://raw.githubusercontent.com/$REPO/main/version.json"

    /**
     * Тот же version.json, но через API содержимого. Нужен потому, что raw
     * отдаётся через CDN и до пяти минут держит старую копию: сразу после
     * выпуска «проверить обновления» отвечало «у вас свежая версия». Ответ
     * API не кэшируется, поэтому он и решает спор.
     */
    const val CONTENTS = "https://api.github.com/repos/$REPO/contents/version.json"

    /** authority своего ContentProvider для раздачи скачанного APK установщику. */
    const val AUTHORITY = "kz.jarvis.app.apk"

    private const val PREFS = "jarvis_update"
    private const val K_CACHED = "cached_release"

    sealed class Result {
        data class Found(val release: Update.Release) : Result()
        object UpToDate : Result()
        data class Failed(val message: String) : Result()
    }

    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Версия установленного приложения — из манифеста, без BuildConfig. */
    fun localVersion(c: Context): String = try {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "0"
    } catch (e: Exception) {
        "0"
    }

    /**
     * Синхронная проверка — только из фонового потока.
     *
     * Порядок источников: свой URL из настроек → GitHub Releases → version.json
     * в ветке main. В отчёте об ошибке видно, что именно ответил каждый адрес,
     * иначе «сервер не ответил» ничего не объясняет.
     */
    /** Где нашлась версия и какая — чтобы отчёт был правдой, а не догадкой. */
    @Volatile
    var lastSource: String = ""
        private set

    @Volatile
    var lastRemote: String = ""
        private set

    /** Кандидат от одного источника. */
    private class Candidate(val release: Update.Release, val source: String, val raw: String)

    /**
     * Синхронная проверка — только из фонового потока.
     *
     * Спрашиваем ВСЕ источники и берём самую свежую версию: свой URL из
     * настроек, GitHub Releases, version.json в main (с обходом кэша CDN) и
     * version.json через API содержимого. Раньше брался первый ответивший —
     * и закэшированная копия могла скрыть новый выпуск.
     */
    fun check(c: Context): Result {
        val log = ArrayList<String>()
        val found = ArrayList<Candidate>()

        fun collect(url: String, accept: String = "application/vnd.github+json", bust: Boolean = false) {
            val target = if (bust) Update.cacheBust(url, System.currentTimeMillis()) else url
            val got = fetch(target, accept)
            var line = describe(url, got)
            val body = got.body
            if (body == null) {
                log += line
                return
            }
            val release = Update.parseAny(body)
            if (release == null) {
                log += line
                return
            }
            if (release.apkUrl == null) {
                // релиз без вложенного APK бесполезен — идём дальше
                line += " (версия ${release.version}, APK не указан)"
                log += line
                return
            }
            log += line
            found += Candidate(release, url.replace("https://", "").take(60), body)
        }

        // 1) свой источник, если задан в настройках
        val custom = Prefs.updateUrl(c)
        if (custom.isNotBlank()) collect(custom, bust = true)
        // 2) GitHub Releases — список, чтобы видеть и предварительные выпуски
        collect(API_LIST)
        // 3) version.json в main: raw (CDN обходим параметром) и API содержимого
        collect(FALLBACK, bust = true)
        collect(CONTENTS, accept = "application/vnd.github.raw")

        if (found.isEmpty()) {
            val hint = when {
                log.all { it.contains("404") } ->
                    "В репозитории пока нет ни релиза с APK, ни version.json в ветке main — " +
                        "обновлению неоткуда взяться. Приложите APK к релизу на GitHub " +
                        "или слейте ветку с version.json в main."
                log.any { it.contains("нет связи") || it.contains("таймаут") } ->
                    "Похоже, нет интернета: ни один адрес не ответил."
                else -> "Все источники ответили, но разобрать версию не удалось."
            }
            return Result.Failed(
                "Проверить обновления не вышло, сэр. $hint\n\nЧто ответили адреса:\n" +
                    log.joinToString("\n")
            )
        }

        var best = found.first()
        for (cand in found) {
            if (Update.isNewer(cand.release.version, best.release.version)) best = cand
        }
        lastSource = best.source
        lastRemote = best.release.version
        sp(c).edit().putString(K_CACHED, best.raw).apply()
        Prefs.setUpdateLastCheck(c, System.currentTimeMillis())
        return if (Update.isNewer(best.release.version, localVersion(c))) Result.Found(best.release)
        else Result.UpToDate
    }

    /** Короткая строка для отчёта в настройках: откуда взялась версия. */
    fun report(): String =
        if (lastSource.isBlank()) "" else "Источник: $lastSource — там версия $lastRemote."

    /** Ответ одного адреса: код состояния и тело, либо причина сбоя. */
    private class Got(val code: Int, val body: String?) {
        val failed: Boolean get() = code != 200 || body == null
    }

    private fun describe(url: String, got: Got): String {
        val name = url.replace("https://", "").take(58)
        return if (got.code == 200 && got.body != null) "$name → 200 OK"
        else if (got.code > 0) "$name → HTTP ${got.code}" else "$name → нет связи"
    }

    private fun fetch(url: String, accept: String = "application/vnd.github+json"): Got = try {
        rawFetch(url, accept)
    } catch (e: Exception) {
        Got(-1, null)
    }

    private fun rawFetch(url: String, accept: String): Got {
        var current = URL(url)
        var redirects = 0
        while (redirects < 4) {
            val conn = current.openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "Jarvis-Android")
            conn.setRequestProperty("Accept", accept)
            val code = conn.responseCode
            if (code in 300..399) {
                val next = conn.getHeaderField("Location") ?: return Got(code, null)
                conn.disconnect()
                current = URL(current, next)
                redirects++
                continue
            }
            if (code != 200) {
                conn.disconnect()
                return Got(code, null)
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()
            return Got(code, text)
        }
        return Got(0, null)
    }

    /** Последний увиденный выпуск — чтобы «обнови джарвиса» работало без повторной проверки. */
    fun cachedRelease(c: Context): Update.Release? {
        val raw = sp(c).getString(K_CACHED, null) ?: return null
        return Update.parse(raw) ?: Update.parseSimple(raw)
    }

    fun forget(c: Context) = sp(c).edit().remove(K_CACHED).apply()

    /** Текст для голоса: проверка + запоминание выпуска. */
    fun checkAndSpeak(c: Context): String = when (val r = check(c)) {
        is Result.Found -> Update.speech(r.release, localVersion(c))
        Result.UpToDate ->
            "У вас свежая версия ${localVersion(c)}, сэр. Обновляться не нужно." +
                if (lastRemote.isNotBlank()) " Источники сообщают $lastRemote." else ""
        is Result.Failed -> r.message
    }

    /**
     * Скачивание APK в кэш. [progress] получает 0..100.
     * Возвращает файл или null (тогда причина — в [lastError]).
     */
    var lastError: String? = null
        private set

    fun download(c: Context, release: Update.Release, progress: (Int) -> Unit = {}): File? {
        val url = release.apkUrl ?: run {
            lastError = "К выпуску ${release.version} не приложен APK."
            return null
        }
        val dir = File(c.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, Update.fileFor(release.version))
        val tmp = File(dir, target.name + ".part")
        // У raw-ссылок тоже бывает кэш: свежеслитый APK ещё пять минут «не
        // существует». Параметр t= заставляет CDN отдать настоящий файл.
        val fresh = Update.cacheBust(url, System.currentTimeMillis())
        return try {
            val conn = URL(fresh).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Jarvis-Android")
            if (conn.responseCode != 200) {
                conn.disconnect()
                lastError = "Сервер отдал ${conn.responseCode} вместо APK."
                return null
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            var done = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        done += read
                        if (total > 0) progress(((done * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            conn.disconnect()
            if (done < 100_000L) {
                lastError = "Файл почти пустой ($done байт) — скачивание сорвалось."
                tmp.delete()
                return null
            }
            // простая проверка целостности: zip-подпись PK и совпадение размера
            val head = tmp.inputStream().use { it.read().toChar() }
            if (head != 'P') {
                lastError = "Скачался не APK (нет подписи PK)."
                tmp.delete()
                return null
            }
            if (release.apkSize > 0 && kotlin.math.abs(tmp.length() - release.apkSize) > 1024) {
                lastError = "Размер файла не совпал с ожидаемым — качаем заново."
                tmp.delete()
                return null
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                lastError = "Не смог сохранить APK в кэш."
                tmp.delete()
                return null
            }
            lastError = null
            progress(100)
            target
        } catch (e: Exception) {
            lastError = "Скачивание не удалось: ${e.message?.take(90)}"
            try { tmp.delete() } catch (e2: Exception) { }
            null
        }
    }

    /** Разрешено ли ставить APK из неизвестных источников. */
    fun canInstall(c: Context): Boolean = try {
        Build.VERSION.SDK_INT < 26 || c.packageManager.canRequestPackageInstalls()
    } catch (e: Exception) {
        true
    }

    /** Открывает системные настройки «Установка неизвестных приложений». */
    fun openInstallSettings(c: Context) {
        try {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                .setData(Uri.parse("package:${c.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(intent)
        } catch (e: Exception) {
            try {
                c.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e2: Exception) { }
        }
    }

    /** Передаёт скачанный APK системному установщику. */
    fun install(c: Context, file: File): Boolean {
        if (!file.exists()) return false
        return try {
            val uri = Uri.parse("content://$AUTHORITY/${Uri.encode(file.name)}")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            c.startActivity(intent)
            true
        } catch (e: Exception) {
            lastError = "Не смог открыть установщик: ${e.message?.take(80)}"
            false
        }
    }

    /** Голосовая команда «обнови джарвиса»: проверка, скачивание, установщик. */
    fun downloadAndInstall(c: Context): String {
        val release = (check(c) as? Result.Found)?.release ?: cachedRelease(c)
            ?: return "Сначала проверю обновления — скажите «проверь обновления»."
        if (!Update.isNewer(release.version, localVersion(c))) {
            return "У вас уже свежая версия ${localVersion(c)}, сэр."
        }
        if (!canInstall(c)) {
            openInstallSettings(c)
            return "Разрешите установку из этого источника в настройках, сэр, " +
                "и повторите «обнови джарвиса»."
        }
        val file = download(c, release)
            ?: return lastError ?: "Не удалось скачать обновление, сэр."
        return if (install(c, file)) {
            "Скачал ${release.version}, сэр. Открыл установщик — подтвердите установку."
        } else {
            lastError ?: "Скачал, но установщик не открылся, сэр."
        }
    }

    // ------------------------------------------------------------------ диалог

    /** Как часто проверять, пока приложение открыто. */
    private const val CHECK_MS = 30 * 60 * 1000L

    /** Как часто проверять в фоне (будильник Android может сдвинуть время). */
    private const val ALARM_MS = 6 * 60 * 60 * 1000L

    private const val K_ALARM = "update_alarm"

    /**
     * Автопроверка: каждые полчаса, пока приложение открыто, и сразу —
     * если новой версии давно не проверяли. Нашлась новая — при включённом
     * «обновляться сразу» скачиваем и открываем установщик без диалога.
     */
    fun maybeAutoCheck(activity: Activity) {
        if (!Prefs.updateAuto(activity)) return
        if (activity.isFinishing || activity.isDestroyed) return
        val since = System.currentTimeMillis() - Prefs.updateLastCheck(activity)
        if (since < CHECK_MS && Prefs.updateLastCheck(activity) != 0L) return
        Thread {
            val result = check(activity.applicationContext)
            if (result !is Result.Found) return@Thread
            if (result.release.version == Prefs.updateSkipVersion(activity)) return@Thread
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (Prefs.updateAutoInstall(activity)) autoInstall(activity, result.release)
                else showDialog(activity, result.release)
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * «Обновиться сразу»: скачать APK и открыть системный установщик без
     * вопросов. Один тап в установщике остаётся — Android не даёт приложению
     * ставить APK молча, это защита системы, а не лень Джарвиса.
     */
    fun autoInstall(activity: Activity, release: Update.Release) {
        if (!Update.isNewer(release.version, localVersion(activity))) return
        if (!canInstall(activity)) {
            // без разрешения «установка из этого источника» установщик не откроется
            openInstallSettings(activity)
            return
        }
        // фоновая проверка могла уже скачать этот APK — не тянем заново
        val ready = File(File(activity.cacheDir, "updates"), Update.fileFor(release.version))
        if (ready.exists() && ready.length() > 100_000 && install(activity, ready)) return
        Thread {
            val file = download(activity.applicationContext, release)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (file != null && install(activity, file)) {
                    try {
                        android.widget.Toast.makeText(
                            activity,
                            "Скачал ${release.version} — подтвердите установку",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    } catch (e: Exception) { }
                } else {
                    try {
                        android.widget.Toast.makeText(
                            activity,
                            lastError ?: "Не удалось скачать обновление",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    } catch (e: Exception) { }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Проверка из фона (будильник): скачиваем APK заранее и кладём уведомление
     * «готово к установке». Открыть установщик из фона Android не разрешает,
     * поэтому одно нажатие по уведомлению — и установщик уже на экране.
     */
    fun backgroundCheck(c: Context) {
        if (!Prefs.updateAuto(c)) return
        val result = check(c)
        if (result !is Result.Found) return
        if (!Update.isNewer(result.release.version, localVersion(c))) return
        if (result.release.version == Prefs.updateSkipVersion(c)) return
        if (!canInstall(c)) return
        val file = download(c, result.release)
        if (file != null && file.exists()) Notify.updateReady(c, result.release.version)
    }

    /** Самый свежий скачанный APK в кэше (для установки по уведомлению). */
    fun cachedApk(c: Context): File? {
        val dir = File(c.cacheDir, "updates")
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".apk") } ?: return null
        return files.maxByOrNull { it.lastModified() }?.takeIf { it.length() > 100_000 }
    }

    /** Установка уже скачанного файла — по нажатию уведомления. */
    fun installCached(c: Context): Boolean {
        val file = cachedApk(c) ?: return false
        if (!canInstall(c)) {
            openInstallSettings(c)
            return false
        }
        return install(c, file)
    }

    /**
     * Будильник фоновой проверки: раз в шесть часов. Перезагрузку переживает
     * через BootReceiver, повторная установка не плодит будильники.
     */
    fun scheduleChecks(c: Context) {
        if (!Prefs.updateAuto(c)) return
        try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            val pi = alarmIntent(c)
            val next = System.currentTimeMillis() + ALARM_MS
            am.setInexactRepeating(
                android.app.AlarmManager.RTC,
                next,
                ALARM_MS,
                pi
            )
        } catch (e: Exception) { }
    }

    fun cancelChecks(c: Context) {
        try {
            val am = c.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            am.cancel(alarmIntent(c))
        } catch (e: Exception) { }
    }

    private fun alarmIntent(c: Context): android.app.PendingIntent = android.app.PendingIntent
        .getBroadcast(
            c, 77,
            Intent(c, UpdateCheckReceiver::class.java).setAction(UpdateCheckReceiver.ACTION_CHECK),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                android.app.PendingIntent.FLAG_IMMUTABLE
        )

    /** Диалог «Доступно обновление» — с реальными кнопками, без обмана. */
    fun showDialog(activity: Activity, release: Update.Release) {
        val local = localVersion(activity)
        val message = buildString {
            append("Установлено: $local\n")
            append("Доступно: ${release.version}\n\n")
            append(Update.notesPreview(release.notes))
        }
        AlertDialog.Builder(activity)
            .setTitle("Обновить Джарвиса?")
            .setMessage(message)
            .setPositiveButton("Скачать и установить") { _, _ -> runInstall(activity, release) }
            .setNegativeButton("Позже", null)
            .setNeutralButton("Не спрашивать") { _, _ ->
                Prefs.setUpdateSkipVersion(activity, release.version)
                Prefs.setUpdateAuto(activity, false)
            }
            .show()
    }

    private fun runInstall(activity: Activity, release: Update.Release) {
        if (!canInstall(activity)) {
            AlertDialog.Builder(activity)
                .setTitle("Нужно разрешение")
                .setMessage(
                    "Android не даёт ставить APK из самого приложения без вашего согласия. " +
                        "Открою настройки — включите «Разрешить установку из этого источника»."
                )
                .setPositiveButton("Открыть настройки") { _, _ -> openInstallSettings(activity) }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Скачиваю ${release.version}…")
            .setMessage("0%")
            .setCancelable(false)
            .create()
        dialog.show()
        Thread {
            val file = download(activity.applicationContext, release) { pct ->
                activity.runOnUiThread {
                    if (dialog.isShowing) dialog.setMessage("$pct%")
                }
            }
            activity.runOnUiThread {
                if (dialog.isShowing) dialog.dismiss()
                if (file == null) {
                    AlertDialog.Builder(activity)
                        .setTitle("Не получилось скачать")
                        .setMessage(lastError ?: "Неизвестная ошибка.")
                        .setPositiveButton("Открыть страницу выпуска", { _, _ ->
                            openPage(activity, release)
                        })
                        .setNegativeButton("Закрыть", null)
                        .show()
                } else if (!install(activity, file)) {
                    AlertDialog.Builder(activity)
                        .setTitle("Установщик не открылся")
                        .setMessage(lastError ?: "Попробуйте ещё раз.")
                        .setPositiveButton("Ок", null)
                        .show()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Страница выпуска в браузере — если установка недоступна. */
    fun openPage(c: Context, release: Update.Release) {
        val url = release.pageUrl.ifBlank { "https://github.com/$REPO/releases" }
        try {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { }
    }
}
