package kz.jarvis.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

/**
 * Фоновая проверка обновлений по будильнику (раз в шесть часов).
 *
 * Зачем отдельный приёмник: «проверить и скачать новую версию» должно
 * случаться и тогда, когда приложение закрыто. Скачать APK из фона можно,
 * а вот открыть установщик — нельзя (Android 10+ запрещает окна из фона),
 * поэтому здесь мы скачиваем заранее и кладём уведомление: одно нажатие, и
 * установщик уже на экране.
 *
 * Долгая работа в приёмнике ограничена, поэтому берём wakelock на время
 * запроса и скачивания (обычно 5–20 секунд) и отпускаем его в finally.
 */
class UpdateCheckReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_CHECK = "kz.jarvis.app.UPDATE_CHECK"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CHECK) return
        val app = context.applicationContext
        if (!Prefs.updateAuto(app)) return

        val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val lock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:update")
        try {
            lock?.acquire(60_000L)
        } catch (e: Exception) { }

        Thread {
            try {
                Updater.backgroundCheck(app)
            } catch (e: Throwable) {
                // тихо: обновление не должно ломать приложение
            } finally {
                try {
                    if (lock?.isHeld == true) lock.release()
                } catch (e: Exception) { }
            }
        }.apply { isDaemon = true }.start()
    }
}
