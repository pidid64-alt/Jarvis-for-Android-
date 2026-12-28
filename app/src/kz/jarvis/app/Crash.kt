package kz.jarvis.app

import android.app.Application
import android.content.Context
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Журнал последнего падения.
 *
 * Зачем: «приложение перезапускается через две секунды после открытия экрана»
 * — это всегда исключение, которое Android не показал. Пишем причину и экран,
 * на котором всё случилось, в файл, а при следующем запуске показываем первую
 * строку в переписке: тогда причину видно без logcat и без догадок.
 *
 * Ничего никуда не отправляем — файл лежит только в приватной папке
 * приложения и стирается, как только показан.
 */
object Crash {

    private const val FILE = "last_crash.txt"

    /** Экран, который был на виду: помогает понять, где именно упало. */
    @Volatile
    var screen: String = ""

    /** Ставим обработчик один раз, в [App.onCreate]. */
    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                save(app, thread.name, error)
            } catch (e: Throwable) {
                // журнал не должен мешать падению
            }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun save(app: Context, threadName: String, error: Throwable) {
        val trace = StringWriter()
        try {
            error.printStackTrace(PrintWriter(trace))
        } catch (e: Throwable) { }
        val when_ = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US).format(Date())
        val where = if (screen.isBlank()) "неизвестно" else screen
        val text = buildString {
            append("Экран: ").append(where).append('\n')
            append("Поток: ").append(threadName).append('\n')
            append("Время: ").append(when_).append("\n\n")
            append(trace.toString().take(4000))
        }
        app.openFileOutput(FILE, Context.MODE_PRIVATE).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * Забрать запись о прошлом падении (и сразу удалить её, чтобы не
     * показывать одно и то же каждый запуск). null — падений не было.
     */
    fun take(c: Context): String? {
        val raw = try {
            c.openFileInput(FILE).use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: Exception) {
            return null
        }
        try {
            c.deleteFile(FILE)
        } catch (e: Exception) { }
        return CrashText.summary(raw)
    }
}
