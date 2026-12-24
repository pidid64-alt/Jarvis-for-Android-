package kz.jarvis.app

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Передняя служба сети Джарвисов: держит процесс живым, пока узел принимает
 * подключения, и показывает постоянное уведомление со статусом.
 *
 * Тип службы — connectedDevice: сеть работает только внутри локальной сети,
 * доступа из интернета у устройства нет.
 */
class NetService : Service() {

    companion object {
        private const val NOTIF_ID = 71
        const val CH_ID = "jarvis_network"

        fun start(c: Context) {
            try {
                val i = Intent(c, NetService::class.java)
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i)
                else c.startService(i)
            } catch (e: Exception) {
                // Android может запретить переднюю службу из фона — сеть
                // продолжит работать, пока приложение открыто
            }
        }

        fun stop(c: Context) {
            try {
                c.stopService(Intent(c, NetService::class.java))
            } catch (e: Exception) { }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        promote()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote()
        return START_STICKY
    }

    private fun promote() {
        try {
            val notification = build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            // без переднего плана служба всё равно работает, пока процесс жив
        }
    }

    private fun build(): Notification {
        val open = PendingIntent.getActivity(
            this, 31,
            Intent(this, NetworkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val peers = NetStore.peers(this)
        val online = peers.count { it.online }
        val text = if (peers.isEmpty()) {
            "Порт ${Prefs.netPort(this)} открыт — жду подключения второго телефона"
        } else {
            "Устройств в сети: ${peers.size}, на связи: $online"
        }
        return Notification.Builder(this, Notify.CH_NETWORK)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Сеть Джарвисов")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(
                "$text\nСоединение только в локальной сети, все сообщения зашифрованы."
            ))
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) { }
        super.onDestroy()
    }
}
