package kz.jarvis.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Экран созвона в сети Джарвисов: видно экран второго телефона, звук в обе
 * стороны, кнопки «Ответить», «Отклонить», «Микрофон», «Конец».
 *
 * Разрешение на показ своего экрана спрашивает система (MediaProjection) —
 * это её правило, обойти нельзя. Свой экран показываем со службы
 * [ScreenCaptureService], приём и передача голоса — в [NetCall].
 */
class NetCallActivity : Activity() {

    companion object {
        private const val REQ_PROJECTION = 0x51

        fun open(c: Context) {
            try {
                c.startActivity(
                    Intent(c, NetCallActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) { }
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var askedScreen = false
    private var deniedScreen = false
    private lateinit var video: ImageView
    private lateinit var status: TextView
    private lateinit var actions: LinearLayout
    private var shownSeq = -1
    private var shownError = ""
    private var polling = true

    private val tick = object : Runnable {
        override fun run() {
            if (!polling) return
            try {
                refresh()
            } catch (e: Throwable) { }
            ui.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        build()
        if (NetCall.state == NetStream.State.CALLING ||
            (NetCall.state == NetStream.State.ACTIVE && !NetCall.sharingScreen)
        ) {
            askScreenPermission()
        }
        NetCall.checkTimeout(this)
        ui.postDelayed(tick, 150)
    }

    override fun onResume() {
        super.onResume()
        polling = true
        ui.postDelayed(tick, 150)
    }

    override fun onPause() {
        polling = false
        ui.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        polling = false
        ui.removeCallbacks(tick)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ экран

    private fun build() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        root.addView(video)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(16), dp(12), dp(16), dp(24))
            setBackgroundColor(0x99000000.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER_HORIZONTAL
        }
        panel.addView(status)
        actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        panel.addView(actions)
        root.addView(panel)
        setContentView(root)
        rebuildActions()
    }

    private fun rebuildActions() {
        actions.removeAllViews()
        when (NetCall.state) {
            NetStream.State.RINGING -> {
                actions.addView(button("Ответить", filled = true) {
                    val speech = NetCall.accept(this)
                    Ui.toast(this, speech)
                })
                actions.addView(button("Отклонить") {
                    Ui.toast(this, NetCall.decline(this))
                    finish()
                })
            }
            NetStream.State.CALLING -> {
                actions.addView(button("Отмена") {
                    Ui.toast(this, NetCall.hangUp(this))
                    finish()
                })
            }
            NetStream.State.ACTIVE -> {
                actions.addView(button("Микрофон") {
                    NetCall.toggleMute()
                    rebuildActions()
                })
                actions.addView(button("Конец", filled = true) {
                    Ui.toast(this, NetCall.hangUp(this))
                    finish()
                })
            }
            NetStream.State.IDLE -> {
                actions.addView(button("Закрыть") { finish() })
            }
        }
    }

    private fun button(text: String, filled: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (filled) setBackgroundColor(0xFF1F6FEB.toInt()) else setBackgroundColor(0xFF30363D.toInt())
            setTextColor(Color.WHITE)
        }

    /** Разрешение системы на показ своего экрана. */
    private fun askScreenPermission() {
        if (askedScreen) return
        askedScreen = true
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
        } catch (e: Exception) {
            NetCall.lastErrorHint(NetStream.noScreenSpeech())
        }
    }

    @Deprecated("MediaProjection требует старый вызов")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode != RESULT_OK || data == null) {
            deniedScreen = true
            NetCall.noteScreenDenied(this)
            // честно сообщаем второму телефону: экрана не будет
            NetHub.tellNoScreen(this)
            return
        }
        ScreenCaptureService.start(this, resultCode, data)
        // служба поднимается в фоне — даём ей мгновение и начинаем показ
        ui.postDelayed({
            NetCall.startScreenSharing(this)
        }, 700)
    }

    // ------------------------------------------------------------------ обновление

    private fun refresh() {
        when (NetCall.state) {
            NetStream.State.IDLE -> {
                status.text = "Созвон завершён"
                video.setImageDrawable(null)
                finishIfIdle()
                return
            }
            NetStream.State.CALLING -> status.text = "Созываю «${NetCall.peerName}»…"
            NetStream.State.RINGING -> status.text = "Созвон от «${NetCall.peerName}». Ответить?"
            NetStream.State.ACTIVE -> status.text = if (NetCall.muted) {
                "На связи · микрофон выключен\n" + screenLine()
            } else {
                "На связи с «${NetCall.peerName}»\n" + screenLine()
            }
        }
        if (actions.childCount == 0) rebuildActions()
        val err = NetCall.lastError
        if (err.isNotBlank() && err != shownError) {
            shownError = err
            Ui.toast(this, err)
        }
        val seq = NetCall.frameSeq
        if (seq != shownSeq) {
            val bytes = NetCall.lastFrame
            if (bytes != null) {
                val bmp: Bitmap? = try {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } catch (e: Throwable) {
                    null
                }
                if (bmp != null) {
                    video.setImageBitmap(bmp)
                    shownSeq = seq
                }
            }
        }
        if (NetCall.state == NetStream.State.ACTIVE && NetCall.framesReceived == 0 &&
            System.currentTimeMillis() - startedWatcher() > 6_000
        ) {
            status.text = "На связи · экрана нет: ${whyNoScreen()}"
        }
    }

    /**
     * Строка про экран: кто показывает и сколько кадров прошло. Раньше при
     * «чёрном экране» нельзя было понять, снимается ли кадр вообще.
     */
    private fun screenLine(): String = when {
        NetCall.framesReceived > 0 ->
            "экран второго телефона · кадров ${NetCall.framesReceived}"
        NetCall.sharingScreen && NetCall.framesSent > 0 ->
            "показываю свой экран · кадров ${NetCall.framesSent} " +
                "(${NetCall.lastFrameBytes / 1024} КБ)"
        NetCall.sharingScreen && NetCall.deniedScreenHint ->
            "свой экран показать не могу: нет разрешения"
        NetCall.sharingScreen && NetCall.tooBigFramesHint ->
            "кадры не влезают в предел сети — уменьшаю"
        else -> "экран пока не пришёл"
    }

    /** Почему кадров нет — по счётчикам, а не на глаз. */
    private fun whyNoScreen(): String = when {
        NetCall.deniedScreenHint || deniedScreen -> "у второго телефона нет разрешения на экран"
        NetCall.tooBigFramesHint -> "кадры второго телефона больше предела сети"
        else -> "экран второго телефона не меняется или разрешение не выдано"
    }

    private var enteredAt = 0L

    private fun startedWatcher(): Long {
        if (enteredAt == 0L) enteredAt = System.currentTimeMillis()
        return enteredAt
    }

    private fun finishIfIdle() {
        if (NetCall.state == NetStream.State.IDLE && enteredAt > 0 &&
            System.currentTimeMillis() - enteredAt > 1_500
        ) {
            finish()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
