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

/**
 * Miuix / HyperOS 风格开关：轨道 52×32dp 胶囊，滑块 24dp 圆，
 * 开启蓝色 #277AF7，关闭 #505050，200ms 弹性滑动 + 按压反馈。
 */
class MiSwitch @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density + 0.5f).toInt()

    private val trackW = dp(52f).toFloat()
    private val trackH = dp(32f).toFloat()
    private val thumbR = dp(12f).toFloat()
    private val inset = dp(4f).toFloat()
    private val trackRect = RectF()

    private val trackOff: Int get() = context.getColor(R.color.os_secondary)
    private val trackOn: Int get() = context.getColor(R.color.os_accent)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33000000") }
    private val thumbEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.parseColor("#33000000")
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    var isChecked: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                animateThumb(value)
            }
        }
    var onCheckedChangeListener: ((Boolean) -> Unit)? = null
    private var thumbPos = 0f          // 0=off 1=on
    private var pressScale = 1f
    private var animator: ValueAnimator? = null
    private var pressAnimator: ValueAnimator? = null

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        // 保持 52×32 的视觉尺寸，热区 48dp 高
        setMeasuredDimension(
            resolveSize(dp(52f).coerceAtLeast(48), widthSpec),
            resolveSize(dp(48f), heightSpec)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val left = (w - trackW) / 2f
        val top = (h - trackH) / 2f
        trackRect.set(left, top, left + trackW, top + trackH)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 轨道颜色按进度插值
        val t = thumbPos
        trackPaint.color = blend(trackOff, trackOn, t)
        canvas.drawRoundRect(trackRect, trackH / 2f, trackH / 2f, trackPaint)

        val cx = trackRect.left + inset + thumbR + (trackW - 2 * inset - 2 * thumbR) * t
        val cy = trackRect.centerY()
        val r = thumbR * pressScale
        // 柔和阴影 + 浅色下提升对比的细描边
        canvas.drawCircle(cx, cy + dp(1f), r, shadowPaint)
        canvas.drawCircle(cx, cy, r, thumbPaint)
        if (!ThemePrefs.isDark(context)) {
            thumbEdgePaint.strokeWidth = dp(0.8f).toFloat()
            canvas.drawCircle(cx, cy, r, thumbEdgePaint)
        }
    }

    private fun blend(c1: Int, c2: Int, t: Float): Int {
        val a = (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * t).toInt()
        val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t).toInt()
        val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t).toInt()
        val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun animateThumb(on: Boolean) {
        animator?.cancel()
        val target = if (on) 1f else 0f
        if (ThemePrefs.reducedMotion(context)) { thumbPos = target; invalidate(); return }
        animator = ValueAnimator.ofFloat(thumbPos, target).apply {
            duration = 360
            interpolator = SpringInterpolator(360, 0.68f)
            addUpdateListener {
                thumbPos = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animatePress(1.1f, 150)
                return true
            }
            MotionEvent.ACTION_UP -> {
                animatePress(1f, 380)
                isChecked = !isChecked
                onCheckedChangeListener?.invoke(isChecked)
                performClick()
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                animatePress(1f, 380)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun animatePress(target: Float, dur: Long) {
        pressAnimator?.cancel()
        if (ThemePrefs.reducedMotion(context)) { pressScale = target; invalidate(); return }
        val start = pressScale
        pressAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = dur
            interpolator = SpringInterpolator(dur, 0.66f)
            addUpdateListener {
                pressScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** 静默设置初始状态，不触发动画和回调 */
    fun setCheckedQuiet(value: Boolean) {
        animator?.cancel()
        pressAnimator?.cancel()
        isChecked = value
        pressScale = 1f
        thumbPos = if (value) 1f else 0f
        invalidate()
    }

    override fun performClick(): Boolean = super.performClick()
}
