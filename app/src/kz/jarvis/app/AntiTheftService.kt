package kz.jarvis.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.sqrt

/** User-enabled, persistent motion alarm. Sensors are evaluated only while locked. */
class AntiTheftService : Service(), SensorEventListener {
    companion object {
    const val ACTION_ARM = "kz.jarvis.app.antitheft.ARM"
    const val ACTION_DISARM = "kz.jarvis.app.antitheft.DISARM"
    const val ACTION_STATUS = "kz.jarvis.app.antitheft.STATUS"
    const val PREFS = "jarvis_antitheft"
    private const val CHANNEL = "jarvis_antitheft"
    private const val NOTIFICATION_ID = 7302
    }

    private lateinit var sensors: SensorManager
    private var accel: Sensor? = null
    private var gyro: Sensor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var tone: ToneGenerator? = null
    private var alarmOn = false
    private var armed = false
    private var locked = false
    private var lastAlarmAt = 0L
    private var ax = 0f; private var ay = 0f; private var az = SensorManager.GRAVITY_EARTH
    private var gx = 0f; private var gy = 0f; private var gz = 0f
    private var lastMotionAt = 0L
    private var lockedSince = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sirenLoop = object : Runnable {
        override fun run() {
            if (!alarmOn) return
            try { tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1_800) } catch (_: Exception) { }
            mainHandler.postDelayed(this, 2_200)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> setLocked(true)
                Intent.ACTION_USER_PRESENT -> setLocked(false)
                Intent.ACTION_SCREEN_ON -> {
                    val km = getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
                    setLocked(km.isDeviceLocked)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Охрана запускается"))
        sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)
        locked = (getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isDeviceLocked
        if (locked) lockedSince = SystemClock.elapsedRealtime()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISARM -> { disarm(); stopSelf(); return START_NOT_STICKY }
            else -> arm()
        }
        return START_STICKY
    }

    private fun arm() {
        armed = true
        alarmOn = false
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        prefs.edit().putBoolean("armed", true).putBoolean("alarm", false).putBoolean("locked", locked).apply()
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock?.isHeld != true) wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:AntiTheft").also {
                it.acquire()
            }
        } catch (_: Exception) { }
        accel?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        gyro?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        updateNotification()
        broadcastState()
    }

    private fun setLocked(value: Boolean) {
        if (value && !locked) lockedSince = SystemClock.elapsedRealtime()
        locked = value
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("locked", locked).apply()
        // Unlocking alone must not silence the alarm; owner confirms disarm explicitly.
        updateNotification()
        broadcastState()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> { ax = event.values[0]; ay = event.values[1]; az = event.values[2] }
            Sensor.TYPE_GYROSCOPE -> { gx = event.values[0]; gy = event.values[1]; gz = event.values[2] }
            else -> return
        }
        val sampleTime = SystemClock.elapsedRealtime()
        if (!armed || !locked || alarmOn || sampleTime - lastAlarmAt < 5_000L || sampleTime - lockedSince < 3_000L) return
        val accelMagnitude = sqrt(ax * ax + ay * ay + az * az)
        val linearAcceleration = abs(accelMagnitude - SensorManager.GRAVITY_EARTH)
        val rotation = sqrt(gx * gx + gy * gy + gz * gz)
        val now = SystemClock.elapsedRealtime()
        val detected = linearAcceleration > 4.5f || (linearAcceleration > 2.2f && rotation > 1.0f)
        if (detected && now - lastMotionAt > 900L) {
            lastMotionAt = now
            triggerAlarm()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun triggerAlarm() {
        alarmOn = true
        lastAlarmAt = SystemClock.elapsedRealtime()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("alarm", true).apply()
        try {
            tone?.release()
            tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            mainHandler.removeCallbacks(sirenLoop)
            mainHandler.post(sirenLoop)
        } catch (_: Exception) { }
        try { (getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator).vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 500, 250, 500), 0)) } catch (_: Exception) { }
        updateNotification()
        broadcastState()
    }

    private fun stopAlarm() {
        alarmOn = false
        mainHandler.removeCallbacks(sirenLoop)
        try { tone?.stopTone(); tone?.release() } catch (_: Exception) { }
        tone = null
        try { (getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator).cancel() } catch (_: Exception) { }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("alarm", false).apply()
    }

    private fun disarm() {
        armed = false
        stopAlarm()
        sensors.unregisterListener(this)
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
        wakeLock = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("armed", false).putBoolean("locked", false).apply()
        broadcastState()
    }

    private fun broadcastState() { sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName)) }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "Защита от кражи", NotificationManager.IMPORTANCE_HIGH)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 7302, Intent(this, AntiTheftActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 7303, Intent(this, AntiTheftService::class.java).setAction(ACTION_DISARM), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle(if (alarmOn) "ТРЕВОГА — движение телефона" else "JARVIS Anti-Theft")
            .setContentText(text).setContentIntent(open).setOngoing(armed || alarmOn).addAction(android.R.drawable.ic_menu_close_clear_cancel, "Отключить", stop).build()
    }

    private fun updateNotification() {
        val text = when { alarmOn -> "Обнаружено движение. Отключите сирену после разблокировки."; locked -> "Охрана активна — телефон заблокирован"; armed -> "Охрана ждёт блокировки экрана"; else -> "Защита выключена" }
        try { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) } catch (_: Exception) { }
    }

    override fun onDestroy() {
        disarm()
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
        try { stopForeground(true) } catch (_: Exception) { }
        super.onDestroy()
    }
}
