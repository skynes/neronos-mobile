package net.skynes.neronos

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import net.skynes.neronos.DragonRoom.State
import kotlin.math.*

internal class AuraView(context: Context) : View(context) {
    var state = State.CONNECTING
        set(value) {
            if (value == field) return
            field = value
            if (value == State.STOPPING) started = SystemClock.uptimeMillis()
            invalidate()
        }
    var muted = false
    var level = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var started = SystemClock.uptimeMillis()
    private var last = started
    private var spectrum = 0f
    private var fog = 1f
    private var volume = 0f
    private var focus = 0f
    private val colors = IntArray(5)
    private val stops = floatArrayOf(0f, .3f, .53f, .79f, 1f)
    private val haze = intArrayOf(0xff3f6fff.toInt(), 0xff984cff.toInt(), 0xff0fccd8.toInt())
    private val clouds = haze.map { RadialGradient(0f, 0f, 1f, it, it and 0xffffff, Shader.TileMode.CLAMP) }

    fun restart() {
        started = SystemClock.uptimeMillis()
        state = State.CONNECTING
        level = 0f
        muted = false
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        val blur = max(1f, min(width, height) * .075f)
        setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP))
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val animate = ValueAnimator.areAnimatorsEnabled()
        val age = (now - started) / 1000f
        val phase = if (animate) age * 1.9f else 0f
        val step = if (animate) 1f - exp(-(now - last).coerceAtMost(100) / 180f) else 1f
        last = now
        val target = when (state) {
            State.AGENT -> .82f
            State.THINKING -> .77f
            State.USER -> .37f
            else -> 0f
        }
        val waiting = state == State.CONNECTING || state == State.RECONNECTING
        spectrum += (target - spectrum) * step
        fog += ((if (waiting) 1f else 0f) - fog) * step
        focus += ((if (state == State.LISTENING || state == State.USER) 1f - spectrum else 0f) - focus) * step
        volume += ((if (muted || !animate) 0f else level.coerceIn(0f, 1f)) - volume) * min(1f, step * 2.5f)
        if (fog > .003f) {
            paint.alpha = (fog * 87).toInt()
            for (index in 0..5) {
                canvas.save()
                canvas.translate(width * (.5f + .43f * sin(phase * .16f + index * 2.1f)),
                    height * (.5f + .52f * sin(phase * .112f + index * 1.62f)))
                canvas.scale(width * (.5f + (index % 2) * .12f), height * .58f)
                paint.shader = clouds[index % 3]
                canvas.drawCircle(0f, 0f, 1f, paint)
                canvas.restore()
            }
        }
        val stopping = state == State.STOPPING
        val duration = if (stopping) .72f else 1.25f
        if (animate && age < duration) {
            paint.shader = null
            for (index in 0..2) {
                val delay = index * if (stopping) .065f else .12f
                val progress = ((age - delay) / (duration - delay)).coerceIn(0f, 1f)
                val eased = progress * progress * (3 - 2 * progress)
                val base = height * if (stopping) 1.12f - eased * 1.5f else -.26f + eased * 1.48f
                path.rewind()
                for (part in 0..32) {
                    val position = part / 32f
                    val crest = base - height * (.14f + index * .018f) * sin(Math.PI.toFloat() * position).coerceAtLeast(0f).pow(.82f)
                    if (part == 0) path.moveTo(0f, crest) else path.lineTo(position * width, crest)
                }
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = height * (.09f + index * .024f)
                paint.color = haze[index]
                paint.alpha = (90 * sin(Math.PI * progress)).toInt()
                canvas.drawPath(path, paint)
            }
            paint.style = Paint.Style.FILL
        }
        val blue = if (state == State.FAILED) 0xffff8e26.toInt() else 0xff2273ff.toInt()
        colors[0] = ColorUtils.blendARGB(blue, 0xffb03bff.toInt(), spectrum * .92f)
        colors[1] = colors[0]
        colors[2] = ColorUtils.blendARGB(blue, 0xffffb022.toInt(), spectrum)
        colors[3] = ColorUtils.blendARGB(blue, 0xff10d3b5.toInt(), spectrum)
        colors[4] = colors[3]
        paint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, colors, stops, Shader.TileMode.CLAMP)
        paint.alpha = ((if (muted) 90f else 234f) * (if (stopping) max(0f, 1 - age / duration) else 1f)).toInt()
        val crest = .14f + volume * .095f
        val right = .83f + sin(phase * .22f) * .025f
        path.rewind()
        path.moveTo(0f, height.toFloat())
        for (part in 0..64) {
            val position = part / 64f
            val hills = .63f * hill(position, .13f, .29f) + hill(position, right, .24f)
            val drift = sin(position * 5 + phase * .32f) * .013f * spectrum + sin(phase * .45f) * .012f
            path.lineTo(position * width, height * (.982f - crest * hills - hill(position, .5f, .105f) * focus * .065f - drift))
        }
        path.lineTo(width.toFloat(), height.toFloat())
        path.close()
        canvas.drawPath(path, paint)
        if (animate && (!stopping || age < duration)) postInvalidateOnAnimation()
    }

    private fun hill(position: Float, center: Float, radius: Float): Float {
        val distance = (position - center) / radius
        return exp(-distance * distance)
    }
}
