package com.hades.frametracer

import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * Miuix 按压反馈：按下 scale(0.96) + 松开回弹（轻微过冲）。
 * 曲线 cubic-bezier 近似，按下 100ms，回弹 200ms。
 */
fun View.applyPressEffect(scaleDown: Float = 0.96f) {
    val pressInterpolator = DecelerateInterpolator(1.5f)
    val releaseInterpolator = OvershootInterpolator(1.2f)
    setOnTouchListener { v, event ->
        if (ThemePrefs.reducedMotion(v.context)) return@setOnTouchListener false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate().cancel()
                v.animate().scaleX(scaleDown).scaleY(scaleDown)
                    .setDuration(100).setInterpolator(pressInterpolator).start()
                false // 不拦截，保证 onClick 正常触发
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().cancel()
                v.animate().scaleX(1f).scaleY(1f)
                    .setDuration(200).setInterpolator(releaseInterpolator).start()
                false
            }
            else -> false
        }
    }
}

/** 给一组 View 批量套用按压动效 */
fun applyPressEffectTo(vararg views: View) = views.forEach { it.applyPressEffect() }
