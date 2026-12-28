package kz.jarvis.app

/**
 * Разбор журнала падения — чистая логика, без Android: поэтому покрыта
 * тестами в tools/LogicTest.kt.
 *
 * Из длинной трассы оставляем три строки, по которым всё понятно без logcat:
 * тип исключения с сообщением, экран и первый кадр стека в нашем коде.
 */
object CrashText {

    /**
     * Короткое объяснение падения. null — если в файле нет ничего осмысленного
     * (пустой журнал, обрезанная запись).
     */
    fun summary(raw: String): String? {
        if (raw.isBlank()) return null
        val lines = raw.lines()
        val exception = lines.firstOrNull { looksLikeError(it) }
            ?: lines.firstOrNull { it.isNotBlank() && !it.startsWith("Экран:") &&
                !it.startsWith("Поток:") && !it.startsWith("Время:") }
            ?: return null
        val screen = lines.firstOrNull { it.trim().startsWith("Экран:") }?.trim()
        val place = lines.firstOrNull {
            val t = it.trim()
            t.startsWith("at ") && t.contains("kz.jarvis.app.")
        }?.trim()
        val out = buildString {
            append(exception.trim().take(300))
            if (screen != null && screen.length > "Экран:".length) {
                append('\n').append(screen.take(80))
            }
            if (place != null) append('\n').append(place.take(200))
        }
        return out.ifBlank { null }
    }

    /** Строка похожа на исключение, а не на кадр стека. */
    private fun looksLikeError(line: String): Boolean {
        val t = line.trim()
        if (t.startsWith("at ") || t.startsWith("Caused by:")) return false
        return t.endsWith("Exception") || t.contains("Exception:") ||
            t.endsWith("Error") || t.contains("Error:")
    }
}
