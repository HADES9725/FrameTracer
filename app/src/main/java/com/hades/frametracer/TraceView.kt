package com.hades.frametracer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 画布位置快照（归一化存储，适配不同 View 尺寸/横竖屏）
 * - scaleRatio: 相对「适应屏幕」缩放的倍数（1f = 刚好完整放进画布）
 * - cxRatio / cyRatio: 画面中心在 View 宽高中的比例
 */
data class TransformSnapshot(
    val scaleRatio: Float,
    val cxRatio: Float,
    val cyRatio: Float
)

class TraceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private val matrix = Matrix()
    private var locked = false             // 全屏防误触锁（隐藏 UI、双击解锁）
    private var transformLocked = false    // 使用态锁（画布位置/缩放不可动，UI 仍在）
    private var hasUserTransform = false

    private val bgPainter = CanvasBgPainter(context)
    /** 画板底色（独立于界面深浅色主题，描摹时画面之外不刺眼） */
    var canvasBg: CanvasBgMode = CanvasBgMode.BLACK
        set(value) { field = value; invalidate() }

    var onUnlockListener: (() -> Unit)? = null
    // 五指轻点 → 切换整套 UI 显隐
    var onToggleUiListener: (() -> Unit)? = null
    // 四指左右滑 → 上一帧(-1) / 下一帧(+1)
    var onSwipeFrameListener: ((Int) -> Unit)? = null

    // 手势开关（由设置控制）
    var fiveFingerEnabled = false
    var fourFingerSwipeEnabled = false

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (locked || transformLocked || multiActive) return false
                val factor = detector.scaleFactor
                matrix.postScale(factor, factor, detector.focusX, detector.focusY)
                hasUserTransform = true
                invalidate()
                return true
            }
        })

    private val gestureDetector = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) {
                    onUnlockListener?.invoke()
                } else if (!transformLocked) {
                    resetTransform()
                }
                return true
            }
        })

    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    // 帧切换微动效（方向感淡入 + 轻移）
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var frameAlpha = 1f
    private var frameShift = 0f
    private var frameAnim: ValueAnimator? = null

    // ===== 多指手势状态 =====
    private var multiActive = false      // 当前是否处于 4/5 指手势中
    private var maxPointers = 0          // 本次手势期间出现的最大手指数
    private var anchorX = 0f             // 当前这段的质心锚点（手指数变化时重置）
    private var anchorY = 0f
    private var reanchor = false         // 手指抬起后质心会跳，下一帧重新锚定
    private var swipeAnchorX = 0f        // 四指滑动起点
    private var swipeAnchored = false
    private var gestureMoved = 0f        // 本次手势内最大质心位移（判断轻点）
    private var startTime = 0L
    private var swipeFired = false       // 四指滑动本次是否已触发（防重复）

    private fun avgX(e: MotionEvent): Float {
        var s = 0f
        for (i in 0 until e.pointerCount) s += e.getX(i)
        return s / e.pointerCount
    }

    private fun avgY(e: MotionEvent): Float {
        var s = 0f
        for (i in 0 until e.pointerCount) s += e.getY(i)
        return s / e.pointerCount
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val count = event.pointerCount
        val action = event.actionMasked
        val density = resources.displayMetrics.density

        // ---------- 多指手势优先（4/5 指，锁定状态下仍可用） ----------
        if (count >= 4 || multiActive) {
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (!multiActive) {
                        multiActive = true
                        maxPointers = count
                        gestureMoved = 0f
                        startTime = System.currentTimeMillis()
                        swipeFired = false
                        swipeAnchored = false
                        dragging = false
                    } else {
                        maxPointers = maxOf(maxPointers, count)
                    }
                    // 手指数量变化 → 质心会跳，重设锚点，避免把「落指」误判成移动
                    anchorX = avgX(event)
                    anchorY = avgY(event)
                    reanchor = false
                    if (count >= 4 && !swipeAnchored) {
                        swipeAnchored = true
                        swipeAnchorX = avgX(event)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    maxPointers = maxOf(maxPointers, count)
                    if (reanchor) {
                        anchorX = avgX(event)
                        anchorY = avgY(event)
                        reanchor = false
                    }
                    val ax = avgX(event)
                    val ay = avgY(event)
                    val moved = hypot(ax - anchorX, ay - anchorY)
                    if (moved > gestureMoved) gestureMoved = moved
                    if (fourFingerSwipeEnabled && count == 4 && !swipeFired) {
                        val dx = ax - swipeAnchorX
                        if (abs(dx) >= 60f * density) {
                            onSwipeFrameListener?.invoke(if (dx > 0) 1 else -1)
                            swipeFired = true
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    maxPointers = maxOf(maxPointers, count)
                    reanchor = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val quick = System.currentTimeMillis() - startTime < 850L
                    // 五指轻点：看整段手势里的最大位移，而不是只剩一根手指时的位置
                    if (action == MotionEvent.ACTION_UP && fiveFingerEnabled &&
                        maxPointers >= 5 && !swipeFired && quick &&
                        gestureMoved < 56f * density
                    ) {
                        onToggleUiListener?.invoke()
                    }
                    multiActive = false
                    maxPointers = 0
                    swipeAnchored = false
                    dragging = false
                }
            }
            return true
        }

        // ---------- 普通 1/2 指：缩放 / 拖动 / 双击 ----------
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                dragging = true
            }
            MotionEvent.ACTION_POINTER_DOWN -> dragging = false
            MotionEvent.ACTION_MOVE -> {
                if (!locked && !transformLocked && dragging && event.pointerCount == 1) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    matrix.postTranslate(dx, dy)
                    hasUserTransform = true
                    lastX = event.x
                    lastY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    fun hasContent(): Boolean = bitmap != null && !bitmap!!.isRecycled && width > 0 && height > 0

    /** 读取当前画布位置与缩放（归一化） */
    fun snapshot(): TransformSnapshot? {
        val bmp = bitmap ?: return null
        if (!hasContent() || bmp.width == 0 || bmp.height == 0) return null
        val vals = FloatArray(9)
        matrix.getValues(vals)
        val scale = vals[Matrix.MSCALE_X]
        val tx = vals[Matrix.MTRANS_X]
        val ty = vals[Matrix.MTRANS_Y]
        val fit = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val cx = tx + bmp.width * scale / 2f
        val cy = ty + bmp.height * scale / 2f
        return TransformSnapshot(scale / fit, cx / width, cy / height)
    }

    /** 恢复保存的位置与缩放 */
    fun applySnapshot(s: TransformSnapshot) {
        val bmp = bitmap ?: return
        if (!hasContent() || bmp.width == 0 || bmp.height == 0) return
        val fit = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val scale = fit * s.scaleRatio
        val tx = s.cxRatio * width - bmp.width * scale / 2f
        val ty = s.cyRatio * height - bmp.height * scale / 2f
        matrix.reset()
        matrix.setScale(scale, scale)
        matrix.postTranslate(tx, ty)
        hasUserTransform = true
        invalidate()
    }

    fun setBitmap(bmp: Bitmap?, keepTransform: Boolean = true) {
        val old = bitmap
        bitmap = bmp
        if (!keepTransform || !hasUserTransform) {
            matrix.reset()
            centerBitmap()
        }
        if (old != null && old != bmp && !old.isRecycled) {
            old.recycle()
        }
        invalidate()
    }

    fun setLocked(value: Boolean) {
        locked = value
        if (!value) dragging = false
    }

    fun setTransformLocked(value: Boolean) {
        transformLocked = value
        if (value) dragging = false
    }

    fun resetTransform() {
        matrix.reset()
        hasUserTransform = false
        centerBitmap()
        invalidate()
    }

    private fun centerBitmap() {
        val bmp = bitmap ?: return
        if (width == 0 || height == 0) return
        val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val sx = (width - bmp.width * scale) / 2f
        val sy = (height - bmp.height * scale) / 2f
        matrix.setScale(scale, scale)
        matrix.postTranslate(sx, sy)
    }

    /** 切帧微动效：轻微方向位移 + 淡入，让手动切帧有「翻过去」的方向感 */
    fun animateFrameIn(dir: Int) {
        frameAnim?.cancel()
        if (dir == 0 || width == 0 || ThemePrefs.reducedMotion(context)) {
            frameAlpha = 1f
            frameShift = 0f
            invalidate()
            return
        }
        val density = resources.displayMetrics.density
        val shift = dir * 14f * density
        frameAlpha = 0.45f
        frameShift = shift
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 170
            interpolator = DecelerateInterpolator(1.7f)
            addUpdateListener {
                val p = it.animatedValue as Float
                frameAlpha = 0.45f + 0.55f * p
                frameShift = shift * (1f - p)
                invalidate()
            }
        }
        frameAnim = anim
        anim.start()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val bmp = bitmap
        if (hasUserTransform && bmp != null && !bmp.isRecycled && oldw > 0 && oldh > 0 && w > 0 && h > 0) {
            // 旋转 / 分屏 / 尺寸变化：按归一化快照重新映射，画布位置缩放不跑偏
            val vals = FloatArray(9)
            matrix.getValues(vals)
            val scale = vals[Matrix.MSCALE_X]
            val tx = vals[Matrix.MTRANS_X]
            val ty = vals[Matrix.MTRANS_Y]
            val fitOld = minOf(oldw.toFloat() / bmp.width, oldh.toFloat() / bmp.height)
            if (fitOld > 0f) {
                val snap = TransformSnapshot(
                    scale / fitOld,
                    (tx + bmp.width * scale / 2f) / oldw,
                    (ty + bmp.height * scale / 2f) / oldh
                )
                applySnapshot(snap)
                return
            }
        }
        if (!hasUserTransform) centerBitmap()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        bgPainter.draw(canvas, canvasBg, width.toFloat(), height.toFloat())
        bitmap?.let {
            if (!it.isRecycled) {
                if (frameAlpha < 0.999f || frameShift != 0f) {
                    canvas.save()
                    canvas.translate(frameShift, 0f)
                    framePaint.alpha = (255 * frameAlpha).toInt().coerceIn(0, 255)
                    canvas.drawBitmap(it, matrix, framePaint)
                    canvas.restore()
                } else {
                    canvas.drawBitmap(it, matrix, null)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        frameAnim?.cancel()
        super.onDetachedFromWindow()
    }
}
