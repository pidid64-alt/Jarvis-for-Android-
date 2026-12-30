package kz.jarvis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Каналы уведомлений и сами уведомления. */
object Notify {

    const val CH_REMINDERS = "jarvis_reminders"
    const val CH_AUTO = "jarvis_auto"
    const val CH_BRIEF = "jarvis_briefing"
    const val CH_NETWORK = "jarvis_network"
    const val CH_SCREEN = "jarvis_screen"
    const val CH_UPDATE = "jarvis_update"
    private const val ID_REMINDER_BASE = 4200

    fun createChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)

        val upd = NotificationChannel(
            CH_UPDATE,
            "Обновления",
            NotificationManager.IMPORTANCE_HIGH
        )
        upd.description = "Новая версия скачана — нажмите, чтобы установить"
        nm.createNotificationChannel(upd)

        val wake = NotificationChannel(
            WakeWordService.CH_ID,
            "Голосовая активация",
            NotificationManager.IMPORTANCE_LOW
        )
        wake.description = "Фоновая служба ожидания команды «Джарвис»"
        wake.setShowBadge(false)
        nm.createNotificationChannel(wake)

        val wifi = NotificationChannel(
            OpenWifiService.CH_ID,
            "Автоподключение к публичному Wi‑Fi",
            NotificationManager.IMPORTANCE_LOW
        )
        wifi.description = "Поиск сетей без пароля, когда у телефона пропал интернет"
        wifi.setShowBadge(false)
        nm.createNotificationChannel(wifi)

        val rem = NotificationChannel(
            CH_REMINDERS,
            "Напоминания",
            NotificationManager.IMPORTANCE_HIGH
        )
        rem.description = "Голосовые напоминания, поставленные командой «напомни …»"
        nm.createNotificationChannel(rem)

        val brief = NotificationChannel(
            CH_BRIEF,
            "Ежедневный доклад",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        brief.description = "Утренний и вечерний доклад о планах, напоминаниях и погоде"
        nm.createNotificationChannel(brief)

        val net = NotificationChannel(
            CH_NETWORK,
            "Сеть Джарвисов",
            NotificationManager.IMPORTANCE_HIGH
        )
        net.description = "Сообщения от подключённых устройств и запросы на подключение"
        nm.createNotificationChannel(net)

        val screen = NotificationChannel(
            CH_SCREEN,
            "Анализ экрана",
            NotificationManager.IMPORTANCE_LOW
        )
        screen.description = "Готовый разбор экрана и работа службы снимка"
        screen.setShowBadge(false)
        nm.createNotificationChannel(screen)

        val auto = NotificationChannel(
            CH_AUTO,
            "Автоответчик",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        auto.description = "Что Джарвис ответил в мессенджерах за вас"
        nm.createNotificationChannel(auto)
    }

    fun reminder(c: Context, text: String) {
        val open = PendingIntent.getActivity(
            c, 1,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_REMINDERS)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Джарвис напоминает")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java)
                .notify(ID_REMINDER_BASE + (System.currentTimeMillis() % 1000).toInt(), n)
        } catch (e: Exception) { /* нет разрешения на уведомления */ }
    }

    /** Готовая презентация: нажатие открывает файл. */
    fun deck(c: Context, title: String, saved: DeckFile.Saved) {
        val uri = saved.uri ?: return
        val open = PendingIntent.getActivity(
            c, 5,
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "text/html")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_REMINDERS)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Презентация готова: $title")
            .setContentText(saved.where)
            .setStyle(Notification.BigTextStyle().bigText("Сохранил в ${saved.where}. Нажмите, чтобы открыть."))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(78, n)
        } catch (e: Exception) { }
    }

    /** Автоответчик: Джарвис ответил в чате. */
    fun autoReplySent(c: Context, appLabel: String, chatTitle: String, reply: String) {
        val open = PendingIntent.getActivity(
            c, 8,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_AUTO)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("$appLabel · ответил $chatTitle")
            .setContentText(reply)
            .setStyle(Notification.BigTextStyle().bigText(
                "Я ответил за вас в чате «$chatTitle»:\n$reply\n\n" +
                    "Выключить автоответ: скажите «выключи автоответ» или в настройках."
            ))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java)
                .notify(ID_REMINDER_BASE + 100, n)
        } catch (e: Exception) { }
    }

    /** Автоответчик: ответить не вышло (нет действия «Ответить» в уведомлении). */
    fun autoReplyNoAction(c: Context, chatTitle: String) {
        autoReplyNote(
            c, "Не смог ответить «$chatTitle»",
            "Мессенджер не прислал действие «Ответить» для этого сообщения — ответьте сами, сэр."
        )
    }

    /** Автоответчик: модель недоступна (нет ключа ИИ). */
    fun autoReplyNoModel(c: Context, chatTitle: String) {
        autoReplyNote(
            c, "Автоответ не сработал («$chatTitle»)",
            "Для автоответов нужен настроенный провайдер ИИ: Настройки → Провайдер ИИ."
        )
    }

    /** Автоответчик: ошибка сети/модели. */
    fun autoReplyError(c: Context, chatTitle: String, msg: String?) {
        autoReplyNote(
            c, "Автоответ не удался («$chatTitle»)",
            "Ошибка: ${msg?.take(120) ?: "неизвестно"}"
        )
    }

    private fun autoReplyNote(c: Context, title: String, text: String) {
        val open = PendingIntent.getActivity(
            c, 9,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_AUTO)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(521, n)
        } catch (e: Exception) { }
    }

    /** Подсказка, почему автоответчик пропустил сообщение (не чаще раза в день). */
    fun autoReplyHint(c: Context, text: String) {
        val open = PendingIntent.getActivity(
            c, 10,
            Intent(c, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_AUTO)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Джарвис · автоответчик")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text + "\n\nНажмите — откроются настройки."))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(522, n)
        } catch (e: Exception) { }
    }

    /** Подсказка после перезагрузки: микрофон-службу нельзя поднять из фона. */
    fun needRestart(c: Context) {
        val open = PendingIntent.getActivity(
            c, 2,
            Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_RESTART_WAKE, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_REMINDERS)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Джарвис не слушает")
            .setContentText("Нажмите, чтобы снова включить ожидание слова «Джарвис»")
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(77, n)
        } catch (e: Exception) { }
    }

    /** Ежедневный доклад (утро/вечер) и напоминание о событии. */
    fun briefing(c: Context, title: String, text: String) {
        val open = PendingIntent.getActivity(
            c, 21,
            Intent(c, BriefingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_BRIEF)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle(title)
            .setContentText(text.lineSequence().firstOrNull() ?: text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java)
                .notify(ID_REMINDER_BASE + 200 + (System.currentTimeMillis() % 50).toInt(), n)
        } catch (e: Exception) { }
    }

    /**
     * Новая версия скачана: установка требует одного нажатия в системном
     * установщике, поэтому из фона показываем это уведомление с переходом
     * сразу в установщик.
     */
    fun updateReady(c: Context, version: String) {
        val open = PendingIntent.getActivity(
            c, 24,
            Intent(c, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_INSTALL_UPDATE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_UPDATE)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Джарвис $version готов к установке")
            .setContentText("Нажмите — откроется установщик, останется подтвердить.")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "Версия $version скачана. Нажмите, чтобы открыть установщик — " +
                        "Android спросит подтверждение, это его правило для любых приложений."
                )
            )
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(4301, n)
        } catch (e: Exception) { }
    }

    /** Сообщение от другого Джарвиса. */
    private const val ID_CALL = 4242

    fun networkMessage(c: Context, deviceName: String, text: String) {
        val open = PendingIntent.getActivity(
            c, 22,
            Intent(c, NetworkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_NETWORK)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("$deviceName · сообщение")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java)
                .notify(ID_REMINDER_BASE + 300 + (System.currentTimeMillis() % 100).toInt(), n)
        } catch (e: Exception) { }
    }

    /** Запрос на подключение нового устройства: нужен ответ пользователя. */
    fun networkPair(c: Context, deviceName: String) {
        val open = PendingIntent.getActivity(
            c, 23,
            Intent(c, NetworkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_NETWORK)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Запрос на подключение")
            .setContentText("«$deviceName» хочет войти в вашу сеть Джарвисов — подтвердите в приложении.")
            .setStyle(
                Notification.BigTextStyle().bigText(
                    "«$deviceName» хочет войти в вашу сеть Джарвисов.\n" +
                        "Откройте «Сеть Джарвисов» и подтвердите подключение — без вашего согласия " +
                        "устройство не получит доступ."
                )
            )
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(331, n)
        } catch (e: Exception) { }
    }

    /** Служба анализа экрана: обязательное уведомление MediaProjection. */
    /**
     * Входящий созвон: нажатие открывает именно экран звонка.
     *
     * Раньше уведомление вело в «Сеть Джарвисов», и человек, приняв вызов,
     * оставался без экрана второго телефона — казалось, что показ не работает.
     */
    fun incomingCall(c: Context, deviceName: String) {
        val open = PendingIntent.getActivity(
            c, 24,
            Intent(c, NetCallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(c, CH_NETWORK)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Созвон от «$deviceName»")
            .setContentText("Откройте, чтобы ответить и увидеть экран второго телефона")
            .setAutoCancel(true)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(ID_CALL, n)
        } catch (e: Exception) { }
    }

    fun cancelCall(c: Context) {
        try {
            c.getSystemService(NotificationManager::class.java).cancel(ID_CALL)
        } catch (e: Exception) { }
    }

    fun screenService(c: Context): Notification =
        Notification.Builder(c, CH_SCREEN)
            .setSmallIcon(R.drawable.ic_mic_bg)
            .setContentTitle("Джарвис анализирует экран")
            .setContentText("Снимок передаётся только по вашей команде")
            .setOngoing(true)
            .build()
}
