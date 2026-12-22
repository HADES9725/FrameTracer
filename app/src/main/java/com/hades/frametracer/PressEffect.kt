package com.hades.frametracer

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * HyperOS 4 / Miuix 玻璃按压反馈：
 * 1. 弹簧缩放（按下 0.96，松开轻微过冲回弹）
 * 2. 圆角高光层（跟随控件圆角，不会漏出方形边角）渐显，作为「按下去」的明确指示
 * 3. 所在 LiquidGlassLayout 容器同步触发折射亮边 / 内阴影 / 触摸流光（见 LiquidGlass.dispatchTouchEvent）
 */
fun View.applyPressEffect(scaleDown: Float = 0.96f, radiusDp: Float = -1f) = applyGlassPress(scaleDown, radiusDp)

/** 圆角高光 Drawable：radiusDp < 0 时按控件高度取胶囊 / 圆形 */
private class RoundedHighlightDrawable(
    private val color: Int,
    private val density: Float,
    private val radiusDp: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var curRadius = 0f

    override fun draw(canvas: Canvas) {
        val b: Rect = bounds
        if (b.isEmpty || paint.alpha == 0) return
        val diag = radiusDp < 0f
        val r = if (diag) minOf(b.width(), b.height()) / 2f else radiusDp * density
        if (r != curRadius) curRadius = r
        rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        paint.color = color
        canvas.drawRoundRect(rect, curRadius, curRadius, paint)
    }

    override fun setAlpha(alpha: Int) {
        if (paint.alpha != alpha) { paint.alpha = alpha; invalidateSelf() }
    }

    override fun getAlpha(): Int = paint.alpha
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

fun View.applyGlassPress(scaleDown: Float = 0.96f, radiusDp: Float = -1f) {
    // 玻璃卡片由 LiquidGlassLayout 自己表达按压，不叠加矩形高光层
    if (this is LiquidGlassLayout) return
    if (getTag(R.id.tag_glass_press) == true) return
    setTag(R.id.tag_glass_press, true)

    val pressInterpolator = SpringInterpolator(150, 0.88f)
    val releaseInterpolator = SpringInterpolator(400, 0.62f)
    val hiBase = if (ThemePrefs.isDark(context)) Color.WHITE else Color.BLACK
    val highlight = RoundedHighlightDrawable(
        Color.argb(0, Color.red(hiBase), Color.green(hiBase), Color.blue(hiBase)),
        resources.displayMetrics.density, radiusDp
    )
    foreground = highlight
    var hlAnimator: ValueAnimator? = null

    fun animateHighlight(target: Int, duration: Long) {
        hlAnimator?.cancel()
        val start = highlight.alpha
        hlAnimator = ValueAnimator.ofInt(start, target).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { highlight.alpha = it.animatedValue as Int }
            start()
        }
    }

    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!ThemePrefs.reducedMotion(v.context)) {
                    v.animate().cancel()
                    v.animate().scaleX(scaleDown).scaleY(scaleDown)
                        .setDuration(150).setInterpolator(pressInterpolator).start()
                }
                animateHighlight(if (ThemePrefs.isDark(v.context)) 36 else 24, 90)
                false // 不拦截，保证 onClick / onLongClick 正常触发
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!ThemePrefs.reducedMotion(v.context)) {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(400).setInterpolator(releaseInterpolator).start()
                }
                animateHighlight(0, 200)
                false
            }
            else -> false
        }
    }
}

/** 给一组 View 批量套用按压动效 */
fun applyPressEffectTo(vararg views: View) = views.forEach { it.applyGlassPress() }

/** 递归给整棵视图树的可点控件挂上统一的玻璃按压反馈（幂等，可重复调用） */
fun View.applyGlassPressToTree() {
    attachGlassPress(this)
    if (this is ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).applyGlassPressToTree()
    }
}

private fun attachGlassPress(v: View) {
    if (!(v.isClickable || v.isLongClickable)) return
    when (v) {
        // 这些控件有专属的触摸/绘制反馈，或由容器自己表达按压
        is MiSlider, is MiSwitch, is MiSegmented, is TraceView,
        is LiquidGlassLayout, is AmbientBackdropView -> return
        else -> {
            val d = v.resources.displayMetrics.density
            when {
                v is CanvasBgPreview -> v.applyGlassPress(0.95f, 12f)
                v is ViewGroup -> v.applyGlassPress(0.985f, 18f)
                v.width > 160 * d -> v.applyGlassPress(0.985f)
                else -> v.applyGlassPress(0.95f)
            }
        }
    }
}
