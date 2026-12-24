package kz.jarvis.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Будильник ежедневного доклада и напоминаний о приближении событий.
 * Работает при закрытом приложении: показывает уведомление и (если не тихие
 * часы) озвучивает доклад, затем ставит следующий будильник.
 */
class BriefingReceiver : BroadcastReceiver() {

    companion object {
        const val EXTRA_KIND = "brief_kind"
        const val EXTRA_TITLE = "brief_title"
        const val EXTRA_AT = "brief_at"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(EXTRA_KIND) ?: Briefing.KIND_MORNING
        val title = intent.getStringExtra(EXTRA_TITLE)
        val at = intent.getLongExtra(EXTRA_AT, 0L)

        val pending = goAsync()
        Thread {
            try {
                Briefing.onAlarm(context, kind, title, at)
            } catch (e: Exception) {
                // без доклада телефон продолжает работать; следующий будильник поставится
                try { Briefing.scheduleAll(context) } catch (e2: Exception) { }
            } finally {
                try { pending.finish() } catch (e: Exception) { }
            }
        }.start()
    }
}
