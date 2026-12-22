package com.hades.frametracer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** HyperOS 4 / Miuix spring curve: damping ~0.72, response ~0.35s */
class SpringInterpolator(
    durationMs: Long = 400L,
    damping: Float = 0.72f
) : TimeInterpolator {

    private val durSec = durationMs.coerceAtLeast(60L).toFloat() / 1000f
    private val z = damping.coerceIn(0.35f, 1f)
    private val wd = sqrt((1f - z * z).coerceAtLeast(0.0001f))
    private val omega = 6.4f / (z * durSec)

    override fun getInterpolation(input: Float): Float {
        if (input <= 0f) return 0f
        if (input >= 1f) return 1f
        val t = input * durSec
        if (z >= 0.999f) {
            val w = 5.5f / durSec
            return 1f - exp(-w * t) * (1f + w * t)
        }
        val decay = exp(-z * omega * t)
        val a = z / wd
        return 1f - decay * (cos(omega * wd * t) + a * sin(omega * wd * t))
    }
}

/** Miuix / HyperOS 4 动效集合 */
object GlassMotion {

    private fun cancelMotion(view: View) {
        (view.getTag(R.id.tag_motion_anim) as? Animator)?.cancel()
        view.animate().cancel()
    }

    private fun addEndListener(anim: Animator, onEnd: () -> Unit) {
        var cancelled = false
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled) onEnd()
            }
        })
    }

    fun springIn(
        view: View,
        delay: Long = 0L,
        fromY: Float = 16f,
        fromX: Float = 0f,
        fromScale: Float = 0.96f,
        duration: Long = 440L,
        damping: Float = 0.74f
    ) {
        if (view.visibility != View.VISIBLE) return
        cancelMotion(view)
        if (ThemePrefs.reducedMotion(view.context)) {
            view.alpha = 1f
            view.translationX = 0f
            view.translationY = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        val d = view.resources.displayMetrics.density
        view.alpha = 0f
        view.translationY = fromY * d
        view.translationX = fromX * d
        view.scaleX = fromScale
        view.scaleY = fromScale
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            startDelay = delay
            interpolator = SpringInterpolator(duration, damping)
            addUpdateListener {
                val p = it.animatedValue as Float
                view.alpha = (p * 1.7f).coerceIn(0f, 1f)
                view.translationY = fromY * d * (1f - p)
                view.translationX = fromX * d * (1f - p)
                val s = fromScale + (1f - fromScale) * p
                view.scaleX = s
                view.scaleY = s
            }
        }
        addEndListener(anim) {
            view.alpha = 1f
            view.translationX = 0f
            view.translationY = 0f
            view.scaleX = 1f
            view.scaleY = 1f
        }
        view.setTag(R.id.tag_motion_anim, anim)
        anim.start()
    }

    fun animateIn(view: View, delay: Long = 0, fromY: Float = 18f) =
        springIn(view, delay, fromY, 0f, 0.97f, 420L, 0.75f)

    fun popIn(view: View, delay: Long = 0) =
        springIn(view, delay, 8f, 0f, 0.86f, 460L, 0.66f)

    /** 原地弹一下（用于按钮状态切换、标签切换，不改变可见性） */
    fun bounce(view: View, fromScale: Float = 0.90f, duration: Long = 360L) {
        if (ThemePrefs.reducedMotion(view.context)) return
        cancelMotion(view)
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = SpringInterpolator(duration, 0.58f)
            addUpdateListener {
                val p = it.animatedValue as Float
                val s = fromScale + (1f - fromScale) * p
                view.scaleX = s
                view.scaleY = s
            }
        }
        addEndListener(anim) { view.scaleX = 1f; view.scaleY = 1f }
        view.setTag(R.id.tag_motion_anim, anim)
        anim.start()
    }

    /** 悬浮键的呼吸感（仅在 UI 隐藏时启用，提示怎么恢复界面） */
    fun breathe(view: View, enable: Boolean) {
        (view.getTag(R.id.tag_motion_anim) as? Animator)?.cancel()
        if (!enable || ThemePrefs.reducedMotion(view.context)) {
            view.scaleX = 1f; view.scaleY = 1f; view.alpha = 1f
            return
        }
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1700
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                view.scaleX = 1f + 0.055f * t
                view.scaleY = 1f + 0.055f * t
                view.alpha = 1f - 0.14f * t
            }
        }
        view.setTag(R.id.tag_motion_anim, anim)
        anim.start()
    }

    /** 工具栏显隐：顶部下滑入场 / 底部上浮入场；隐藏时向外滑出并淡出，不再瞬间 GONE */
    fun showBars(show: Boolean, top: View, bottom: View) {
        val ctx = top.context
        val d = ctx.resources.displayMetrics.density
        top.animate().cancel()
        bottom.animate().cancel()
        if (ThemePrefs.reducedMotion(ctx)) {
            top.visibility = if (show) View.VISIBLE else View.GONE
            bottom.visibility = if (show) View.VISIBLE else View.GONE
            top.translationY = 0f; bottom.translationY = 0f
            top.alpha = 1f; bottom.alpha = 1f
            return
        }
        if (show) {
            top.visibility = View.VISIBLE
            bottom.visibility = View.VISIBLE
            top.translationY = -(if (top.height > 0) top.height else (110 * d).toInt()).toFloat() - 18 * d
            bottom.translationY = (if (bottom.height > 0) bottom.height else (96 * d).toInt()).toFloat() + 18 * d
            top.alpha = 0f
            bottom.alpha = 0f
            top.animate().translationY(0f).alpha(1f).setDuration(420)
                .setInterpolator(SpringInterpolator(420, 0.82f)).start()
            bottom.animate().translationY(0f).alpha(1f).setDuration(460)
                .setInterpolator(SpringInterpolator(460, 0.82f)).start()
        } else {
            val topOut = -(if (top.height > 0) top.height else (110 * d).toInt()).toFloat() - 18 * d
            val bottomOut = (if (bottom.height > 0) bottom.height else (96 * d).toInt()).toFloat() + 18 * d
            top.animate().translationY(topOut).alpha(0f).setDuration(220)
                .setInterpolator(AccelerateInterpolator(1.6f))
                .withEndAction { if (top.alpha < 0.08f) top.visibility = View.GONE }.start()
            bottom.animate().translationY(bottomOut).alpha(0f).setDuration(240)
                .setInterpolator(AccelerateInterpolator(1.6f))
                .withEndAction { if (bottom.alpha < 0.08f) bottom.visibility = View.GONE }.start()
        }
    }

    private fun applyDialogDim(window: android.view.Window?, from: Float, to: Float, duration: Long) {
        val w = window ?: return
        val attrs = w.attributes
        ValueAnimator.ofFloat(from, to).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                attrs.dimAmount = it.animatedValue as Float
                w.attributes = attrs
            }
            start()
        }
    }

    /** 兼容旧入口：对 MiuixDialog 直接 show（入场由 MiuixDialog.show 驱动） */
    fun animateDialog(view: View, dialog: Dialog) {
        if (dialog is MiuixDialog) {
            if (!dialog.isShowing) dialog.show()
            return
        }
        dialog.show()
    }

    /** Activity 进入：内容淡入 + 轻微横移（比系统默认转场更柔和） */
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

/**
 * HyperOS 4 / Miuix 弹窗：统一宽度（避免 show 之后改布局导致的宽度跳变）、
 * 背景 dim 渐入渐出 + 内容弹簧入场 / 加速退场（点取消、点遮罩、返回键都走退场动画）。
 */
class MiuixDialog(activity: Activity, content: View) : Dialog(activity, R.style.Theme_FrameTracer_Dialog) {

    private val contentView = content
    private var closing = false
    private var dimAnim: ValueAnimator? = null
    private var contentAnim: ValueAnimator? = null

    init {
        setContentView(content)
        window?.let { w ->
            val dm = activity.resources.displayMetrics
            val width = (dm.widthPixels * 0.90f).toInt().coerceAtMost(920)
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val lp = w.attributes
            lp.dimAmount = 0f
            w.attributes = lp
        }
        // 点空白处关闭同样走退场动画
        setCanceledOnTouchOutside(true)
    }

    override fun show() {
        val reduced = ThemePrefs.reducedMotion(context)
        contentView.animate().cancel()
        dimAnim?.cancel(); contentAnim?.cancel()
        if (reduced) {
            contentView.alpha = 1f; contentView.translationY = 0f
            contentView.scaleX = 1f; contentView.scaleY = 1f
            window?.let { w ->
                val lp = w.attributes
                lp.dimAmount = 0.36f
                w.attributes = lp
            }
            super.show()
            return
        }
        val d = context.resources.displayMetrics.density
        contentView.alpha = 0f
        contentView.translationY = 40 * d
        contentView.scaleX = 0.93f
        contentView.scaleY = 0.93f
        super.show()
        window?.let { w ->
            val lp = w.attributes
            lp.dimAmount = 0f
            w.attributes = lp
        }
        val attrs = window?.attributes
        dimAnim = ValueAnimator.ofFloat(0f, 0.36f).apply {
            duration = 240
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                window?.let { w ->
                    val lp = w.attributes
                    lp.dimAmount = it.animatedValue as Float
                    w.attributes = lp
                }
            }
            start()
        }
        contentAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 430
            interpolator = SpringInterpolator(430, 0.78f)
            addUpdateListener {
                val p = it.animatedValue as Float
                contentView.alpha = (p * 1.8f).coerceIn(0f, 1f)
                contentView.translationY = 40 * d * (1f - p)
                val s = 0.93f + 0.07f * p
                contentView.scaleX = s
                contentView.scaleY = s
            }
            start()
        }
    }

    override fun dismiss() {
        if (closing) return
        val activity = context as? Activity
        if (isFinishingOrDestroyed(activity) || !isShowing || ThemePrefs.reducedMotion(context)) {
            super.dismiss()
            return
        }
        closing = true
        val d = context.resources.displayMetrics.density
        contentView.animate().cancel()
        dimAnim?.cancel(); contentAnim?.cancel()
        val startDim = window?.attributes?.dimAmount ?: 0.36f
        val dv = ValueAnimator.ofFloat(startDim, 0f).apply {
            duration = 180
            interpolator = AccelerateInterpolator(1.4f)
            addUpdateListener {
                window?.let { w ->
                    val lp = w.attributes
                    lp.dimAmount = it.animatedValue as Float
                    w.attributes = lp
                }
            }
        }
        dv.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                closing = false
                if (isShowing) super@MiuixDialog.dismiss()
            }
        })
        dimAnim = dv
        dv.start()
        contentAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 190
            interpolator = AccelerateInterpolator(1.5f)
            addUpdateListener {
                val p = it.animatedValue as Float
                contentView.alpha = 1f - p
                contentView.translationY = 26 * d * p
                val s = 1f - 0.04f * p
                contentView.scaleX = s
                contentView.scaleY = s
            }
            start()
        }
    }

    private fun isFinishingOrDestroyed(activity: Activity?): Boolean =
        activity == null || activity.isFinishing || activity.isDestroyed

    override fun onBackPressed() {
        dismiss()
    }
}
