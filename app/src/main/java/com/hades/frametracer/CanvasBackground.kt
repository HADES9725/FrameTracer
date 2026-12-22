package com.hades.frametracer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** 画板底色模式：视频 / 图片画面之外的画布背景 */
enum class CanvasBgMode(val key: String, val label: String) {
    THEME("theme", "跟随主题"),
    BLACK("black", "纯黑"),
    GRAY("gray", "深灰"),
    GRID("grid", "网格"),
    CHECKER("checker", "透明格");

    companion object {
        const val PREF_KEY = "canvas_bg"

        fun from(key: String?): CanvasBgMode = values().firstOrNull { it.key == key } ?: BLACK

        fun read(context: Context): CanvasBgMode = from(
            context.getSharedPreferences("frame_tracer_settings", Context.MODE_PRIVATE)
                .getString(PREF_KEY, null)
        )
    }
}

/**
 * 画板底色绘制器。图案（网格 / 棋盘）用一次性生成的 tile + BitmapShader 平铺，
 * 单次 drawRect 完成，切帧重绘不会有逐格绘制的开销。
 */
class CanvasBgPainter(private val context: Context) {

    private val fill = Paint()
    private val density = context.resources.displayMetrics.density
    private var tileMode: CanvasBgMode? = null
    private var tileShader: BitmapShader? = null

    fun draw(canvas: Canvas, mode: CanvasBgMode, w: Float, h: Float) {
        fill.reset()
        fill.color = Color.WHITE
        when (mode) {
            CanvasBgMode.THEME -> fill.color = context.getColor(R.color.os_surface_page)
            CanvasBgMode.BLACK -> fill.color = Color.parseColor("#FF0B0B0B")
            CanvasBgMode.GRAY -> fill.color = Color.parseColor("#FF2C2C2C")
            CanvasBgMode.GRID, CanvasBgMode.CHECKER -> fill.shader = tile(mode)
        }
        canvas.drawRect(0f, 0f, w, h, fill)
    }

    private fun tile(mode: CanvasBgMode): BitmapShader {
        tileMode?.let { if (it == mode) tileShader?.let { s -> return s } }
        val cell = (if (mode == CanvasBgMode.CHECKER) 16f else 28f) * density
        val n = cell.toInt().coerceAtLeast(8)
        val size = n * 2
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (mode == CanvasBgMode.CHECKER) {
            c.drawColor(Color.parseColor("#FFFFFFFF"))
            val p = Paint().apply { color = Color.parseColor("#FFC9C9C9") }
            c.drawRect(0f, 0f, n.toFloat(), n.toFloat(), p)
            c.drawRect(n.toFloat(), n.toFloat(), size.toFloat(), size.toFloat(), p)
        } else {
            c.drawColor(Color.parseColor("#FF171717"))
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF404040")
                strokeWidth = 1f * density
            }
            c.drawLine(0f, 0f, size.toFloat(), 0f, p)
            c.drawLine(0f, 0f, 0f, size.toFloat(), p)
            c.drawLine(0f, n.toFloat(), size.toFloat(), n.toFloat(), p)
            c.drawLine(n.toFloat(), 0f, n.toFloat(), size.toFloat(), p)
        }
        val shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        tileMode = mode
        tileShader = shader
        return shader
    }
}

/** 设置页里的画板底色预览色块：与画布共用 CanvasBgPainter，所见即所得 */
class CanvasBgPreview @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var mode: CanvasBgMode = CanvasBgMode.BLACK
        set(value) { field = value; invalidate() }
    var picked: Boolean = false
        set(value) { field = value; invalidate() }

    private val painter = CanvasBgPainter(context)
    private val density = resources.displayMetrics.density
    private val radius = 12f * density
    private val path = Path()
    private val bounds = RectF()
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = context.getColor(R.color.os_outline)
    }
    private val selectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = context.getColor(R.color.os_accent)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.os_accent)
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        bounds.set(0f, 0f, w, h)
        path.reset()
        path.addRoundRect(bounds, radius, radius, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(path)
        painter.draw(canvas, mode, w, h)
        canvas.restore()

        canvas.drawPath(path, if (picked) selectPaint else edgePaint)
        if (picked) {
            val cx = w - 11f * density
            val cy = h - 11f * density
            val r = 8f * density
            canvas.drawCircle(cx, cy, r, dotPaint)
            val s = 3f * density
            val cp = Path().apply {
                moveTo(cx - s, cy)
                lineTo(cx - s * 0.15f, cy + s * 0.8f)
                lineTo(cx + s, cy - s * 0.8f)
            }
            canvas.drawPath(cp, checkPaint)
        }
    }
}
