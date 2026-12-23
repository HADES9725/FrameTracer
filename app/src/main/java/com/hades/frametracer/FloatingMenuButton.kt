package com.hades.frametracer

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageButton
import kotlin.math.abs

/**
 * 工作台右侧的悬浮菜单键：
 * - 上下拖动：自由调整竖直位置（由 MainActivity 持久化）
 * - 单击：仅用于隐藏界面（隐藏 / 锁定状态下单击不恢复，避免误触）
 * - 双击：解除隐藏 / 锁定并恢复整套 UI
 */
class FloatingMenuButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ImageButton(context, attrs, defStyleAttr) {

    var onSingleTapListener: (() -> Unit)? = null
    var onDoubleTapListener: (() -> Unit)? = null
    /** 拖动结束时回调：按钮中心在父容器高度中的比例（0..1） */
    var onDragEndListener: ((Float) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val edgeMargin = 8f * resources.displayMetrics.density

    private var downX = 0f
    private var downY = 0f
    private var startTranslationY = 0f
    private var dragging = false
    private var awaitingSecondTap = false
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    private val singleTapRunnable = Runnable {
        if (!dragging) onSingleTapListener?.invoke()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                startTranslationY = translationY
                dragging = false
                isPressed = true
                val now = SystemClock.uptimeMillis()
                awaitingSecondTap = now - lastTapTime <= doubleTapTimeout &&
                    abs(event.rawX - lastTapX) <= touchSlop * 2f &&
                    abs(event.rawY - lastTapY) <= touchSlop * 2f
                if (awaitingSecondTap) removeCallbacks(singleTapRunnable)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val totalDx = event.rawX - downX
                val totalDy = event.rawY - downY
                if (!dragging && abs(totalDy) > touchSlop && abs(totalDy) >= abs(totalDx)) {
                    dragging = true
                    awaitingSecondTap = false
                    removeCallbacks(singleTapRunnable)
                }
                if (dragging) {
                    val parentH = (parent as? View)?.height ?: 0
                    if (parentH > 0) {
                        val avail = ((parentH - height) / 2f - edgeMargin).coerceAtLeast(0f)
                        translationY = (startTranslationY + totalDy).coerceIn(-avail, avail)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                isPressed = false
                if (dragging) {
                    dragging = false
                    lastTapTime = 0L
                    val parentH = (parent as? View)?.height ?: 0
                    if (parentH > 0) {
                        onDragEndListener?.invoke(
                            (0.5f + translationY / parentH).coerceIn(0f, 1f)
                        )
                    }
                    return true
                }
                val moved = abs(event.rawX - downX) > touchSlop || abs(event.rawY - downY) > touchSlop
                if (moved) {
                    lastTapTime = 0L
                    return true
                }
                if (awaitingSecondTap) {
                    awaitingSecondTap = false
                    lastTapTime = 0L
                    onDoubleTapListener?.invoke()
                } else {
                    lastTapTime = SystemClock.uptimeMillis()
                    lastTapX = event.rawX
                    lastTapY = event.rawY
                    postDelayed(singleTapRunnable, doubleTapTimeout)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                dragging = false
                awaitingSecondTap = false
                lastTapTime = 0L
                removeCallbacks(singleTapRunnable)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
