package com.hades.frametracer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * Miuix / HyperOS 风格滑块：细轨道 + 圆形拇指 + 拖动数值气泡。
 * 轨道底 rgba(255,255,255,0.15)，填充主色 #277AF7，拇指白圆带阴影。
 */
class MiSlider @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density + 0.5f).toInt()

    private val trackH = dp(12f).toFloat()
    private val thumbR = dp(9f).toFloat()
    private val bubbleH = dp(34f).toFloat()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33000000") }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.parseColor("#22000000")
    }
    private val bubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(13f).toFloat()
        textAlign = Paint.Align.CENTER
    }

    init {
        fillPaint.color = context.getColor(R.color.os_accent)
        trackPaint.color = context.getColor(R.color.os_slider_bg)
        bubblePaint.color = context.getColor(R.color.os_surface_card_2)
        bubbleTextPaint.color = context.getColor(R.color.os_content_primary)
    }

    var max: Int = 29
        set(value) { field = maxOf(1, value); progress = min(progress, field); invalidate() }
    var progress: Int = 0
        set(value) { field = value.coerceIn(0, max); invalidate() }
    var onValueChangeListener: ((Int) -> Unit)? = null
    /** 把 progress 转成气泡文本，默认显示 progress+1 */
    var valueFormatter: ((Int) -> String)? = null

    private var dragging = false
    private var thumbScale = 1f
    private var bubbleAlpha = 0f
    private var scaleAnimator: ValueAnimator? = null

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = thumbR + dp(2f)
        val startX = pad
        val endX = width - pad
        val span = max(1f, endX - startX)
        // 上方预留数值气泡空间，避免气泡被父布局裁掉
        val cy = if (height > dp(56f)) height - dp(22f).toFloat() else height / 2f
        val ratio = progress / max.toFloat()
        val thumbX = startX + span * ratio

        // 轨道
        val trackTop = cy - trackH / 2f
        canvas.drawRoundRect(RectF(startX, trackTop, endX, cy + trackH / 2f), trackH / 2f, trackH / 2f, trackPaint)
        // 填充
        if (ratio > 0f) {
            canvas.drawRoundRect(RectF(startX, trackTop, thumbX, cy + trackH / 2f), trackH / 2f, trackH / 2f, fillPaint)
        }
        // 拇指（阴影 + 白圆）
        val r = thumbR * thumbScale
        canvas.drawCircle(thumbX, cy + dp(1f), r, shadowPaint)
        canvas.drawCircle(thumbX, cy, r, thumbPaint)

        // 数值气泡
        if (bubbleAlpha > 0.01f) {
            val text = valueFormatter?.invoke(progress) ?: "${progress + 1}"
            val tw = bubbleTextPaint.measureText(text)
            val bw = max(tw + dp(24f), dp(52f).toFloat())
            val bx = min(max(thumbX - bw / 2f, 4f), width - bw - 4f)
            val by = cy - dp(44f)
            bubblePaint.alpha = (bubbleAlpha * 255).toInt()
            bubbleBorderPaint.alpha = (bubbleAlpha * 255).toInt()
            bubbleTextPaint.alpha = (bubbleAlpha * 255).toInt()
            val rect = RectF(bx, by, bx + bw, by + bubbleH)
            canvas.drawRoundRect(rect, dp(10f).toFloat(), dp(10f).toFloat(), bubblePaint)
            canvas.drawRoundRect(rect, dp(10f).toFloat(), dp(10f).toFloat(), bubbleBorderPaint)
            canvas.drawText(text, bx + bw / 2f, by + bubbleH / 2f + dp(5f), bubbleTextPaint)
        }
    }

    private fun updateFromX(x: Float) {
        val pad = thumbR + dp(2f)
        val startX = pad
        val span = max(1f, (width - pad) - startX)
        val ratio = ((x - startX) / span).coerceIn(0f, 1f)
        val next = (ratio * max).toInt()
        if (next != progress) {
            progress = next
            onValueChangeListener?.invoke(next)
        }
    }

    private fun animateScale(target: Float, bubble: Float) {
        scaleAnimator?.cancel()
        if (ThemePrefs.reducedMotion(context)) {
            thumbScale = target; bubbleAlpha = bubble; invalidate(); return
        }
        val startS = thumbScale
        val startB = bubbleAlpha
        val dur = if (target > startS) 170L else 360L
        scaleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            interpolator = SpringInterpolator(dur, 0.62f)
            addUpdateListener {
                val t = it.animatedValue as Float
                thumbScale = (startS + (target - startS) * t).coerceIn(0.7f, 1.45f)
                bubbleAlpha = (startB + (bubble - startB) * t).coerceIn(0f, 1f)
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent.requestDisallowInterceptTouchEvent(true)
                animateScale(1.25f, 1f)
                updateFromX(event.x)
                performClick()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateFromX(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                animateScale(1f, 0f)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun setProgressQuiet(value: Int) {
        progress = value.coerceIn(0, max)
        bubbleAlpha = 0f
        thumbScale = 1f
        invalidate()
    }

    override fun performClick(): Boolean = super.performClick()
}
