package kz.jarvis.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.sqrt

/** Classification is deliberately UNKNOWN unless Android exposes positively identified evidence. */
enum class UnlockMethod { BIOMETRIC, DEVICE_CREDENTIAL, UNKNOWN }
enum class MotionState { NORMAL, POSSIBLE_PICKUP, SUSPICIOUS_MOVEMENT, STRONG_MOTION_EVENT, UNKNOWN }
enum class RiskLevel { LOW, MEDIUM, HIGH, CRITICAL }

data class AuthTimes(val biometric: Long, val credential: Long, val bootElapsed: Long)

object UnlockClassifier {
    fun classify(previous: AuthTimes, current: AuthTimes): UnlockMethod {
        if (current.bootElapsed < previous.bootElapsed || current.biometric < 0 || current.credential < 0) return UnlockMethod.UNKNOWN
        val bioChanged = current.biometric > previous.biometric
        val credentialChanged = current.credential > previous.credential
        return when {
            bioChanged && !credentialChanged -> UnlockMethod.BIOMETRIC
            credentialChanged && !bioChanged -> UnlockMethod.DEVICE_CREDENTIAL
            else -> UnlockMethod.UNKNOWN
        }
    }
}

data class SensorProfile(val gravity: Float, val accelNoise: Float, val gyroNoise: Float, val calibratedAt: Long)

class MotionAnalyzer(private val profile: SensorProfile? = null, private val sensitivity: Float = 1f) {
    private var peak = 0f
    private var orientation = 0f
    private var samples = 0
    fun add(accelX: Float, accelY: Float, accelZ: Float, gyroMagnitude: Float): MotionState {
        val magnitude = sqrt(accelX * accelX + accelY * accelY + accelZ * accelZ)
        val dynamic = kotlin.math.abs(magnitude - (profile?.gravity ?: SensorManager.GRAVITY_EARTH))
        peak = maxOf(peak, dynamic)
        orientation = maxOf(orientation, gyroMagnitude)
        samples++
        if (samples < 3) return MotionState.NORMAL
        val threshold = (profile?.accelNoise?.times(5f) ?: 3.8f).coerceAtLeast(2.5f) / sensitivity.coerceIn(.5f, 2f)
        return when {
            peak > threshold * 2f && orientation > 2.8f -> MotionState.STRONG_MOTION_EVENT
            peak > threshold && orientation > 1.2f -> MotionState.SUSPICIOUS_MOVEMENT
            peak > 1.1f -> MotionState.POSSIBLE_PICKUP
            else -> MotionState.NORMAL
        }
    }
    fun reset() { peak = 0f; orientation = 0f; samples = 0 }
}

object RiskScoringEngine {
    fun score(unlock: UnlockMethod, calibrated: Boolean, motion: MotionState, biometricVerified: Boolean?): RiskLevel {
        if (biometricVerified == false) return RiskLevel.CRITICAL
        if (unlock == UnlockMethod.DEVICE_CREDENTIAL && biometricVerified != true) return RiskLevel.HIGH
        var points = if (!calibrated) 1 else 0
        points += when (motion) {
            MotionState.SUSPICIOUS_MOVEMENT -> 2
            MotionState.STRONG_MOTION_EVENT -> 3
            MotionState.POSSIBLE_PICKUP -> 1
            else -> 0
        }
        return when { points >= 4 -> RiskLevel.CRITICAL; points >= 2 -> RiskLevel.HIGH; points == 1 -> RiskLevel.MEDIUM; else -> RiskLevel.LOW }
    }
}

/** Local, opt-in sensor calibration/monitoring primitives; no identity inference. */
class SensorMonitor(context: Context, private val onMotion: (MotionState) -> Unit) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyro = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var analyzer = MotionAnalyzer()
    private var ax = 0f; private var ay = 0f; private var az = SensorManager.GRAVITY_EARTH
    private var gx = 0f; private var gy = 0f; private var gz = 0f
    fun available(): Pair<Boolean, Boolean> = Pair(accel != null, gyro != null)
    fun start(performance: Boolean = false) {
        val rate = if (performance) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_NORMAL
        accel?.let { manager.registerListener(this, it, rate) }
        gyro?.let { manager.registerListener(this, it, rate) }
    }
    fun stop() = manager.unregisterListener(this)
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> { ax = event.values[0]; ay = event.values[1]; az = event.values[2] }
            Sensor.TYPE_GYROSCOPE -> { gx = event.values[0]; gy = event.values[1]; gz = event.values[2] }
        }
        val state = analyzer.add(ax, ay, az, sqrt(gx * gx + gy * gy + gz * gz))
        if (state != MotionState.NORMAL) onMotion(state)
    }
}

/** UI for explicit anti-theft arming/disarming. */
class AntiTheftActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var armButton: Button
    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { renderState() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
        }
        layout.addView(TextView(this).apply {
            text = "JARVIS ANTI-THEFT\n\nЗащита сработает при движении телефона, когда экран выключен. Для работы нужна постоянно активная служба; режим может расходовать заряд. Способ разблокировки Android приложению не сообщает."
            textSize = 18f
        })
        status = TextView(this).apply { textSize = 17f; setPadding(0, 24, 0, 24) }
        layout.addView(status)
        armButton = Button(this).apply {
            text = "Включить защиту"
            setOnClickListener {
                val intent = Intent(this@AntiTheftActivity, AntiTheftService::class.java)
                    .setAction(AntiTheftService.ACTION_ARM)
                try {
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
                    status.text = "Запускаю защиту… заблокируйте экран, чтобы поставить датчики на охрану."
                } catch (_: Exception) {
                    status.text = "Не удалось запустить защиту. Разрешите уведомления и повторите попытку."
                }
            }
        }
        layout.addView(armButton)
        layout.addView(Button(this).apply {
            text = "Отключить защиту / сирену"
            setOnClickListener {
                startService(Intent(this@AntiTheftActivity, AntiTheftService::class.java).setAction(AntiTheftService.ACTION_DISARM))
                status.text = "Защита выключена"
            }
        })
        layout.addView(Button(this).apply {
            text = "Проверить датчики"
            setOnClickListener {
                val (a, g) = SensorMonitor(this@AntiTheftActivity) {}.available()
                val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                status.text = "Акселерометр: ${if (a) "доступен" else "нет"}\nГироскоп: ${if (g) "доступен" else "нет"}\nСейчас устройство заблокировано: ${km.isDeviceLocked}\nМетод разблокировки: Android не предоставляет его этому приложению"
            }
        })
        setContentView(layout)
        renderState()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(AntiTheftService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(stateReceiver, filter)
        renderState()
    }

    override fun onPause() {
        try { unregisterReceiver(stateReceiver) } catch (_: Exception) { }
        super.onPause()
    }

    private fun renderState() {
        val prefs = getSharedPreferences(AntiTheftService.PREFS, Context.MODE_PRIVATE)
        val armed = prefs.getBoolean("armed", false)
        val alarm = prefs.getBoolean("alarm", false)
        val locked = prefs.getBoolean("locked", false)
        status.text = when {
            alarm -> "ТРЕВОГА: обнаружено движение! Отключите сирену кнопкой ниже."
            !armed -> "Защита выключена"
            locked -> "Защита включена: экран заблокирован, датчики активны"
            else -> "Защита включена и ждёт блокировки экрана"
        }
        armButton.isEnabled = !armed
    }
}
