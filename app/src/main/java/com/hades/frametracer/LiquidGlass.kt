package com.hades.frametracer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatDelegate
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 主题 / 玻璃 / 动效偏好统一管理 */
object ThemePrefs {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2
    private const val KEY_THEME = "theme_mode"
    private const val KEY_GLASS = "liquid_glass"
    private const val KEY_MOTION = "rich_motion"

    fun apply(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode(context)) {
                LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    fun mode(context: Context): Int =
        context.getSharedPreferences("frame_tracer_settings", Context.MODE_PRIVATE).getInt(KEY_THEME, SYSTEM)

    fun setMode(context: Context, mode: Int) {
        context.getSharedPreferences("frame_tracer_settings", Context.MODE_PRIVATE)
            .edit().putInt(KEY_THEME, mode).apply()
        apply(context)
    }

    fun isDark(context: Context): Boolean {
        val ui = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return ui == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    fun glassEnabled(context: Context): Boolean =
        context.getSharedPreferences("frame_tracer_settings", Context.MODE_PRIVATE).getBoolean(KEY_GLASS, true)

    fun motionEnabled(context: Context): Boolean =
        context.getSharedPreferences("frame_tracer_settings", Context.MODE_PRIVATE).getBoolean(KEY_MOTION, true)

    fun reducedMotion(context: Context): Boolean {
        if (!motionEnabled(context)) return true
        val scale = android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        )
        return scale < 0.5f
    }
}

/** 背景环境光场：让玻璃与氛围背景共享同一组流动光斑（柔光玻璃「感知环境色」） */
internal object AmbientField {
    var phase: Float = 0f

    fun spots(w: Float, h: Float): List<Triple<Float, Float, Float>> {
        val p = phase
        return listOf(
            Triple(
                w * (0.18f + 0.06f * sin(p)),
                h * (0.16f + 0.05f * cos(p * 0.8f)),
                maxOf(w, h) * 0.55f
            ),
            Triple(
                w * (0.84f + 0.05f * cos(p * 0.7f)),
                h * (0.42f + 0.08f * sin(p * 0.6f)),
                maxOf(w, h) * 0.48f
            ),
            Triple(
                w * (0.45f + 0.08f * sin(p * 0.5f + 1.2f)),
                h * (0.92f + 0.04f * cos(p)),
                maxOf(w, h) * 0.44f
            )
        )
    }
}

/** 柔和流动的氛围背景，位于库页面底层，供玻璃层呼应 */
class AmbientBackdropView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spotPaints: List<Paint>
    private val spotColors: List<Int>
    private var animator: ValueAnimator? = null
    private var shaderCacheW = 0f
    private var shaderCacheH = 0f
    private var shaderCachePhase = -999f

    init {
        setWillNotDraw(false)
        spotColors = listOf(
            context.getColor(R.color.os_ambient_a),
            context.getColor(R.color.os_ambient_b),
            context.getColor(R.color.os_ambient_c)
        )
        spotPaints = spotColors.map { c -> Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c } }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bgPaint.color = context.getColor(R.color.os_surface_page)
        shaderCachePhase = -999f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        // 相位变化很慢，量化后缓存梯度，避免每帧重建全屏 RadialGradient
        val qPhase = (AmbientField.phase * 12f).toInt() / 12f
        if (qPhase != shaderCachePhase || w != shaderCacheW || h != shaderCacheH) {
            shaderCacheW = w; shaderCacheH = h; shaderCachePhase = qPhase
            val spots = AmbientField.spots(w, h)
            spots.forEachIndexed { i, (cx, cy, r) ->
                spotPaints[i].shader = RadialGradient(cx, cy, r, spotColors[i], Color.TRANSPARENT, Shader.TileMode.CLAMP)
            }
        }
        spotPaints.forEach { canvas.drawRect(0f, 0f, w, h, it) }
    }

    private fun startAnim() {
        if (animator != null || ThemePrefs.reducedMotion(context)) return
        animator = ValueAnimator.ofFloat(AmbientField.phase, AmbientField.phase + (Math.PI * 2).toFloat()).apply {
            duration = 18000
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                AmbientField.phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnim() {
        animator?.cancel()
        animator = null
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startAnim() else stopAnim()
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }
}

/**
 * HyperOS 4 / Miuix 内容卡片容器。
 * 纯色（或半透）大圆角卡片 + 极淡镜面扫光 + 点按流光；
 * 无硬描边、无 elevation / shadowLayer 阴影（避免按钮与卡片出现灰色轮廓重影）。
 * 深浅色由 colors.xml / values-night/colors.xml 自动适配，API 24+ 全部可用。
 */
open class LiquidGlassLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val clipPath = Path()
    private val bounds = RectF()

    /** 1f = 柔光玻璃（全光效），0f = 轻透磨砂（纯色卡片） */
    var glassStrength: Float = 1f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    /** 圆角（dp），默认 20dp（Miuix Card 大圆角哲学） */
    var cornerRadiusDp: Float = 20f
        set(value) { field = value; invalidate() }

    /** 平板/大屏下限制最大宽度（dp），0 = 不限制；配合 layout_gravity=center_horizontal 居中 */
    var maxWidthDp: Float = 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxWidthDp > 0f && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
            val maxPx = (maxWidthDp * resources.displayMetrics.density + 0.5f).toInt()
            if (MeasureSpec.getSize(widthMeasureSpec) > maxPx) {
                super.onMeasure(MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.EXACTLY), heightMeasureSpec)
                return
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var lightX = 0.24f
    private var lightY = 0.12f
    private var touchX = 0.5f
    private var touchY = 0.5f
    private var glow = 0f
    private var glowAnimator: ValueAnimator? = null
    private var press = 0f
    private var pressAnimator: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        clipChildren = false
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val r = dp(cornerRadiusDp).coerceAtMost(min(w, h) / 2f)
        bounds.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(bounds, r, r, Path.Direction.CW)

        val glass = ThemePrefs.glassEnabled(context)
        val strength = if (glass) glassStrength else 0f

        // HyperOS / Miuix Card：纯色（或半透）卡片底 + 极轻顶部亮度，无描边、无外阴影
        val base = context.getColor(if (glass) R.color.os_surface_glass else R.color.os_surface_card)
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            tintColor(base, 1.04f), base, Shader.TileMode.CLAMP
        )
        canvas.drawPath(clipPath, fillPaint)

        // 静态扫光用中性白（不再用蓝色，避免浅色白卡上出现淡蓝斜纹「脏」感）
        val specAlpha = if (ThemePrefs.isDark(context)) 12 else 16
        specPaint.shader = LinearGradient(
            w * (lightX - 0.45f), 0f, w * (lightX + 0.55f), h,
            intArrayOf(Color.TRANSPARENT, withAlpha(Color.WHITE, specAlpha), Color.TRANSPARENT),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )

        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(bounds, specPaint)

        // 按下内阴影：上下边缘暗化，表达玻璃「沉入」的厚度感（不画外部轮廓，杜绝重影）
        if (press > 0.01f) {
            val shade = (26 * press).toInt()
            shadePaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(withAlpha(Color.BLACK, shade), Color.TRANSPARENT, Color.TRANSPARENT,
                    withAlpha(Color.BLACK, (shade * 0.6f).toInt())),
                floatArrayOf(0f, 0.22f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(bounds, shadePaint)
        }

        if (glass && strength > 0.05f) {
            // 点按 / 拖拽流光（澎湃 OS 4「点按有光，光效跟随轨迹」）
            if (glow > 0.01f) {
                val cx = w * touchX; val cy = h * touchY
                glowPaint.shader = RadialGradient(
                    cx, cy, maxOf(w, h) * 0.60f,
                    withAlpha(context.getColor(R.color.os_accent_on_container), (82 * glow * strength).toInt()),
                    Color.TRANSPARENT, Shader.TileMode.CLAMP
                )
                canvas.drawRect(bounds, glowPaint)
            }
            // 按下折射亮边：clip 内只留内侧一半，像光线沿玻璃边缘折回
            if (press > 0.01f) {
                rimPaint.strokeWidth = dp(2.4f)
                rimPaint.color = withAlpha(Color.WHITE, (128 * press * strength).toInt())
                canvas.drawPath(clipPath, rimPaint)
            }
        }
        canvas.restore()
    }

    /** 顶部比底部略亮，模拟 HyperOS 内容卡片的微渐变，绝不产生轮廓/阴影 */
    private fun tintColor(base: Int, boost: Float): Int = Color.argb(
        Color.alpha(base),
        (Color.red(base) * boost).toInt().coerceIn(0, 255),
        (Color.green(base) * boost).toInt().coerceIn(0, 255),
        (Color.blue(base) * boost).toInt().coerceIn(0, 255)
    )

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun setGlow(target: Float) {
        if (ThemePrefs.reducedMotion(context)) { glow = 0f; invalidate(); return }
        glowAnimator?.cancel()
        val start = glow
        glowAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = if (target > start) 140 else 320
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                glow = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** 按下时的整体轻微下沉（与内阴影、折射亮边一起构成「有重量」的玻璃按压） */
    private fun applyPressTransform() {
        scaleX = 1f - 0.006f * press
        scaleY = 1f - 0.006f * press
        translationY = dp(1f) * press
    }

    private fun setPress(target: Float) {
        pressAnimator?.cancel()
        if (ThemePrefs.reducedMotion(context)) {
            press = target
            applyPressTransform()
            invalidate()
            return
        }
        val start = press
        pressAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = if (target > start) 120 else 260
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                press = it.animatedValue as Float
                applyPressTransform()
                invalidate()
            }
            start()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = (ev.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                touchY = (ev.y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                setGlow(1f)
                setPress(1f)
            }
            MotionEvent.ACTION_MOVE -> {
                touchX = (ev.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                touchY = (ev.y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                setGlow(0f)
                setPress(0f)
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}

/** Miuix / HyperOS 4 动效集合 */
object GlassMotion {
    fun animateIn(view: View, delay: Long = 0, fromY: Float = 18f) {
        if (ThemePrefs.reducedMotion(view.context)) return
        val d = view.resources.displayMetrics.density
        view.alpha = 0f
        view.translationY = fromY * d
        view.scaleX = 0.97f
        view.scaleY = 0.97f
        view.animate().cancel()
        view.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setStartDelay(delay).setDuration(340)
            .setInterpolator(DecelerateInterpolator(1.5f)).start()
    }

    fun popIn(view: View, delay: Long = 0) {
        if (ThemePrefs.reducedMotion(view.context)) return
        view.alpha = 0f
        view.scaleX = 0.86f
        view.scaleY = 0.86f
        view.animate().cancel()
        view.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setStartDelay(delay).setDuration(300)
            .setInterpolator(OvershootInterpolator(1.3f)).start()
    }

    /** Miuix DialogMotion：从下方弹入 + 轻微缩放 */
    fun animateDialog(view: View, dialog: Dialog) {
        val reduced = ThemePrefs.reducedMotion(view.context)
        if (!reduced) {
            val d = view.resources.displayMetrics.density
            view.alpha = 0f
            view.translationY = 36 * d
            view.scaleX = 0.94f
            view.scaleY = 0.94f
        }
        dialog.show()
        dialog.window?.let { w ->
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            w.windowManager.defaultDisplay.getMetrics(dm)
            w.setLayout(
                (dm.widthPixels * 0.90f).toInt().coerceAtMost(920),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        if (reduced) return
        view.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(320).setInterpolator(DecelerateInterpolator(1.5f)).start()
    }

    /** Activity 进入：内容淡入 + 轻微上浮（比系统默认转场更柔和） */
    fun enterActivity(activity: Activity) {
        if (ThemePrefs.reducedMotion(activity)) {
            activity.overridePendingTransition(0, 0)
            return
        }
        activity.overridePendingTransition(R.anim.mi_enter, R.anim.mi_exit)
    }

    fun backActivity(activity: Activity) {
        if (ThemePrefs.reducedMotion(activity)) {
            activity.overridePendingTransition(0, 0)
            return
        }
        activity.overridePendingTransition(R.anim.mi_back_enter, R.anim.mi_back_exit)
    }
}

/** 限宽线性容器：大屏（平板横屏）时内容不再无限拉伸，居中成一块舒适的版心 */
class MaxWidthLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : android.widget.LinearLayout(context, attrs) {
    var maxWidthDp: Float = 920f
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxWidthDp > 0f && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
            val maxPx = (maxWidthDp * resources.displayMetrics.density + 0.5f).toInt()
            if (MeasureSpec.getSize(widthMeasureSpec) > maxPx) {
                super.onMeasure(MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.EXACTLY), heightMeasureSpec)
                return
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** 简单的 Miuix 分段胶囊选择器（跟随系统 / 浅色 / 深色） */
class MiSegmented @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    var labels: List<String> = emptyList()
        set(value) { field = value; build(); requestLayout() }
    var selectedIndex: Int = 0
        set(value) { field = value.coerceIn(0, (labels.size - 1).coerceAtLeast(0)); updateIndicator() }

    var onSelect: ((Int) -> Unit)? = null

    private val childViews = mutableListOf<View>()
    private val pill = View(context).apply {
        background = resources.getDrawable(R.drawable.bg_segment_pill, null)
    }
    private var indicatorLeft = 0f
    private var indicatorTarget = 0f
    private var pillAnimator: ValueAnimator? = null

    init {
        clipChildren = false
        addView(pill, LayoutParams(0, 0))
    }

    private fun build() {
        childViews.forEach { removeView(it) }
        childViews.clear()
        labels.forEachIndexed { idx, label ->
            val tv = android.widget.TextView(context).apply {
                text = label
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setTextColor(context.getColor(
                    if (idx == selectedIndex) R.color.os_accent_on_container else R.color.os_content_secondary
                ))
                applyPressEffect(0.95f)
                setOnClickListener {
                    selectedIndex = idx
                    onSelect?.invoke(idx)
                }
            }
            childViews.add(tv)
            addView(tv, LayoutParams(0, 0))
        }
    }

    private fun updateIndicator() {
        pill.visibility = if (labels.isEmpty() || width == 0) View.GONE else View.VISIBLE
        if (labels.isEmpty() || width == 0) return
        childViews.forEachIndexed { idx, v ->
            (v as android.widget.TextView).setTextColor(
                context.getColor(if (idx == selectedIndex) R.color.os_accent_on_container else R.color.os_content_secondary)
            )
        }
        val segW = (width - dp(6f)) / labels.size
        indicatorTarget = dp(3f).toFloat() + selectedIndex * segW.toFloat()
        if (ThemePrefs.reducedMotion(context) || indicatorLeft == 0f) {
            indicatorLeft = indicatorTarget
            pill.x = indicatorLeft
            return
        }
        pillAnimator?.cancel()
        pillAnimator = ValueAnimator.ofFloat(indicatorLeft, indicatorTarget).apply {
            duration = 260
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                indicatorLeft = it.animatedValue as Float
                pill.x = indicatorLeft
            }
            start()
        }
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            MeasureSpec.AT_MOST -> minOf(MeasureSpec.getSize(widthMeasureSpec), dp(400f))
            else -> dp(320f)
        }
        val h = dp(40f)
        setMeasuredDimension(w, h)
        pill.visibility = if (labels.isEmpty()) View.GONE else View.VISIBLE
        val segW = (w - dp(6f)) / labels.size.coerceAtLeast(1)
        childViews.forEach {
            it.measure(MeasureSpec.makeMeasureSpec(segW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h - dp(6f), MeasureSpec.EXACTLY))
        }
        pill.measure(MeasureSpec.makeMeasureSpec(segW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h - dp(6f), MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val pad = dp(3f)
        val segW = (width - pad * 2) / labels.size.coerceAtLeast(1)
        childViews.forEachIndexed { idx, v ->
            v.layout(pad + idx * segW, pad, pad + (idx + 1) * segW, height - pad)
        }
        pill.layout(0, pad, segW, height - pad)
        indicatorLeft = pad.toFloat() + selectedIndex * segW.toFloat()
        pill.x = indicatorLeft
        pill.y = 0f
    }
}
