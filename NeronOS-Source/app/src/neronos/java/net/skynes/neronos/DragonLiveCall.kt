package net.skynes.neronos

import android.Manifest
import android.app.Dialog
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.*
import android.widget.*
import com.f2p.neron.R
import net.skynes.neronos.DragonRoom.State
import net.skynes.neronos.voice.ListeningState
import java.util.UUID

internal class DragonLiveCall(private val host: DragonChatActivity, private val account: NeronAccountChat) :
    Dialog(host, android.R.style.Theme_Material_NoActionBar), DragonRoom.Listener {
    private val aura = AuraView(context)
    private val symbol = Symbol()
    private val status = label(16f, Color.WHITE)
    private val transcript = label(14f, 0xffc3c7d0.toInt())
    private val mic = Control(false)
    private val hangup = Control(true)
    private val retry = Button(context)
    private var session: DragonRoom? = null
    private var taskStatus = ""
    private var closed = false
    private val resetTask = Runnable { task("") }
    private val finish = Runnable { dismiss() }
    var chatId: UUID? = null
        private set

    private fun dp(size: Int) = (size * context.resources.displayMetrics.density).toInt()

    private fun label(size: Float, ink: Int) = TextView(context).apply {
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(ink)
        setPadding(dp(22), 0, dp(22), 0)
        maxLines = 4
        ellipsize = TextUtils.TruncateAt.START
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setCanceledOnTouchOutside(false)
        val root = FrameLayout(context)
        root.setBackgroundColor(Color.BLACK)
        root.addView(aura, -1, -1)
        root.addView(symbol, -1, -1)
        val content = FrameLayout(context)
        root.addView(content, -1, -1)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            content.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(Space(context), LinearLayout.LayoutParams(-1, 0, .30f))
        labels.addView(status, LinearLayout.LayoutParams(-1, 0, .14f))
        labels.addView(Space(context), LinearLayout.LayoutParams(-1, 0, .15f))
        labels.addView(transcript, LinearLayout.LayoutParams(-1, 0, .30f))
        labels.addView(Space(context), LinearLayout.LayoutParams(-1, 0, .11f))
        content.addView(labels, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(88) })
        val controls = LinearLayout(context).apply { gravity = Gravity.CENTER }
        controls.addView(mic, dp(54), dp(54))
        controls.addView(retry)
        controls.addView(hangup, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginStart = dp(16) })
        content.addView(controls, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(32)
        })
        mic.setOnClickListener {
            mic.isEnabled = false
            session?.microphone(!aura.muted)
        }
        hangup.contentDescription = host.getString(R.string.dragon_end_call)
        hangup.setOnClickListener { end() }
        retry.setText(R.string.dragon_retry_call)
        retry.setOnClickListener { connect() }
        setContentView(root)
        state(State.CONNECTING)
        mic.contentDescription = host.getString(R.string.dragon_mute)
        root.post { if (isShowing && !closed) connect() }
    }

    private fun connect() {
        session?.close()
        task("")
        caption("")
        aura.restart()
        state(State.CONNECTING)
        val next = DragonRoom(host, account, this)
        session = next
        next.start()
    }

    override fun allowed() = !closed && isShowing && !host.isDestroyed && !host.isFinishing &&
        !host.getSystemService(KeyguardManager::class.java).isDeviceLocked && !ListeningState.paused(host) &&
        host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && account.signedIn()

    override fun state(state: State) {
        if (closed) return
        aura.state = state
        symbol.invalidate()
        val failed = state == State.FAILED
        retry.visibility = if (failed) View.VISIBLE else View.GONE
        mic.visibility = if (failed) View.GONE else View.VISIBLE
        if (state == State.CONNECTING || state == State.RECONNECTING || state == State.STOPPING) mic.isEnabled = false
        mic.alpha = if (mic.isEnabled) 1f else .45f
        if (failed) { taskStatus = ""; transcript.text = "" }
        renderStatus()
    }

    private fun renderStatus() {
        val text = when (aura.state) {
            State.CONNECTING -> R.string.dragon_connecting
            State.RECONNECTING -> R.string.dragon_reconnecting
            State.STOPPING -> R.string.dragon_ending
            State.FAILED -> R.string.dragon_call_error
            else -> when {
                taskStatus == "working" -> R.string.dragon_task
                taskStatus == "success" -> R.string.dragon_done
                taskStatus == "failure" -> R.string.dragon_task_failed
                aura.state == State.AGENT -> R.string.dragon_agent_voice
                aura.muted -> R.string.dragon_muted
                aura.state == State.USER -> R.string.dragon_user_voice
                aura.state == State.THINKING -> R.string.dragon_generating
                else -> R.string.dragon_listening
            }
        }
        status.setText(text)
    }

    override fun task(state: String) {
        taskStatus = state
        symbol.invalidate()
        status.removeCallbacks(resetTask)
        if (state == "success" || state == "failure") status.postDelayed(resetTask, 2500)
        renderStatus()
    }

    override fun muted(value: Boolean) {
        aura.muted = value
        symbol.invalidate()
        mic.contentDescription = host.getString(if (value) R.string.dragon_unmute else R.string.dragon_mute)
        mic.isEnabled = true
        mic.alpha = 1f
        mic.invalidate()
        renderStatus()
    }

    override fun caption(text: String) { transcript.text = text }
    override fun level(value: Float) { aura.level = value }

    private fun release() {
        closed = true
        status.removeCallbacks(resetTask)
        chatId = session?.chatId ?: chatId
        session?.close()
        session = null
    }

    override fun end() {
        if (closed) return
        state(State.STOPPING)
        release()
        hangup.isEnabled = false
        hangup.postDelayed(finish, 720)
    }

    override fun dismiss() {
        hangup.removeCallbacks(finish)
        release()
        super.dismiss()
    }

    private inner class Symbol : View(host) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xfff3f8ff.toInt()
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2f
        }
        private val spark = Path().apply {
            moveTo(0f, -17f)
            quadTo(3f, -3f, 15f, 0f)
            quadTo(3f, 3f, 0f, 17f)
            quadTo(-3f, 3f, -15f, 0f)
            quadTo(-3f, -3f, 0f, -17f)
        }
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
            frame.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(0x88206fff.toInt(), 0xaab03bff.toInt(), 0x88ffb022.toInt()), null, Shader.TileMode.CLAMP)
            frame.strokeWidth = resources.displayMetrics.density
        }
        override fun onDraw(canvas: Canvas) {
            val scale = minOf(width / 620f, height / 360f)
            if (taskStatus == "working") {
                val edge = 10 * scale
                canvas.drawRoundRect(edge, edge, width - edge, height - edge, 28 * scale, 28 * scale, frame)
            }
            canvas.translate(width * .5f, height * .44f)
            canvas.scale(scale, scale)
            ink.style = Paint.Style.STROKE
            when {
                aura.state == State.STOPPING -> return
                aura.state == State.FAILED || taskStatus == "failure" -> {
                    canvas.drawLine(-11f, -11f, 11f, 11f, ink)
                    canvas.drawLine(-11f, 11f, 11f, -11f, ink)
                }
                taskStatus == "success" -> {
                    canvas.drawLine(-17f, 0f, -4f, 11f, ink)
                    canvas.drawLine(-4f, 11f, 18f, -12f, ink)
                }
                aura.state == State.THINKING || taskStatus == "working" -> {
                    ink.style = Paint.Style.FILL
                    val motion = android.animation.ValueAnimator.areAnimatorsEnabled()
                    for (index in 0..2) {
                        val offset = if (motion) kotlin.math.sin(drawingTime * .003 - index * .8).toFloat() * 5 else 0f
                        canvas.drawCircle((index - 1) * 13f, offset, 3f, ink)
                    }
                    if (motion) postInvalidateOnAnimation()
                }
                aura.state == State.AGENT -> {
                    ink.style = Paint.Style.FILL
                    canvas.drawPath(spark, ink)
                }
                aura.state == State.LISTENING || aura.state == State.USER -> {
                    canvas.drawRoundRect(-7f, -14f, 7f, 9f, 7f, 7f, ink)
                    canvas.drawArc(-12f, -11f, 12f, 13f, 0f, 180f, false, ink)
                    canvas.drawLine(0f, 13f, 0f, 19f, ink)
                    canvas.drawLine(-6f, 19f, 6f, 19f, ink)
                    if (aura.muted) canvas.drawLine(-16f, -16f, 16f, 16f, ink)
                }
            }
        }
    }

    private inner class Control(private val end: Boolean) : View(host) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
        }
        init {
            val disk = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (end) 0xffef4444.toInt() else 0xff172034.toInt())
            }
            background = RippleDrawable(ColorStateList.valueOf(0x44ffffff), disk, null)
            isFocusable = true
        }
        override fun onDraw(canvas: Canvas) {
            canvas.translate(width / 2f, height / 2f)
            canvas.scale(width / 54f, height / 54f)
            if (end) {
                canvas.drawLine(-6f, -6f, 6f, 6f, ink)
                canvas.drawLine(-6f, 6f, 6f, -6f, ink)
            } else {
                canvas.drawRoundRect(-3.5f, -10f, 3.5f, 3f, 3.5f, 3.5f, ink)
                canvas.drawArc(-7.5f, -8f, 7.5f, 7f, 0f, 180f, false, ink)
                canvas.drawLine(0f, 7f, 0f, 10f, ink)
                if (aura.muted) canvas.drawLine(-10f, -10f, 10f, 10f, ink)
            }
        }
    }
}
