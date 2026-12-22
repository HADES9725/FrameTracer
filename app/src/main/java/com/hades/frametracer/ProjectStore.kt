package com.hades.frametracer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 最近描绘项目缓存（视频 + 画布位置 + 隐藏帧 + 播放参数 + 缩略图） */
data class RecentProject(
    val uri: String,
    val name: String,
    val fps: Int,
    val playFps: Int,
    val mirrored: Boolean,
    val activePresetName: String?,
    val transform: TransformSnapshot?,
    val transformLocked: Boolean,
    val currentIndex: Int,
    val visible: List<Boolean>,
    val updatedAt: Long,
    val thumbPath: String? = null,
    val pinned: Boolean = false,
    val frameCount: Int = 0,
    val customName: Boolean = false
)

/** 项目库统一存储，最多 8 条，供库首页与描摹工作台共享 */
object ProjectStore {
    private const val KEY = "recent_projects"
    private const val MAX = 8

    fun load(context: Context): MutableList<RecentProject> {
        val prefs = context.getSharedPreferences("frame_tracer_settings", Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return mutableListOf()
        val result = mutableListOf<RecentProject>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val uri = obj.optString("uri", "")
            if (uri.isEmpty()) continue
            val t = obj.optJSONArray("transform")
            val snap = if (t != null && t.length() == 3) {
                TransformSnapshot(
                    t.getDouble(0).toFloat(),
                    t.getDouble(1).toFloat(),
                    t.getDouble(2).toFloat()
                )
            } else null
            val vis = obj.optJSONArray("visible")
            val visible = if (vis != null) {
                (0 until vis.length()).map { vis.optBoolean(it, true) }
            } else emptyList()
            val thumb = obj.optString("thumb", "")
            result.add(RecentProject(
                uri = uri,
                name = obj.optString("name", "未命名视频"),
                fps = obj.optInt("fps", 12),
                playFps = obj.optInt("play_fps", 12),
                mirrored = obj.optBoolean("mirrored", false),
                activePresetName = obj.optString("active_preset", "").ifEmpty { null },
                transform = snap,
                transformLocked = obj.optBoolean("transform_locked", false),
                currentIndex = obj.optInt("current_index", 0),
                visible = visible,
                updatedAt = obj.optLong("updated_at", 0L),
                thumbPath = thumb.ifEmpty { null },
                pinned = obj.optBoolean("pinned", false),
                frameCount = obj.optInt("frame_count", visible.size),
                customName = obj.optBoolean("custom_name", false)
            ))
        }
        return result.sortedByDescending { it.updatedAt }.toMutableList()
    }

    fun save(context: Context, list: List<RecentProject>) {
        val arr = JSONArray()
        list.take(MAX).forEach { p ->
            val obj = JSONObject()
            obj.put("uri", p.uri)
            obj.put("name", p.name)
            obj.put("fps", p.fps)
            obj.put("play_fps", p.playFps)
            obj.put("mirrored", p.mirrored)
            obj.put("active_preset", p.activePresetName ?: "")
            obj.put("transform_locked", p.transformLocked)
            obj.put("current_index", p.currentIndex)
            obj.put("updated_at", p.updatedAt)
            obj.put("pinned", p.pinned)
            obj.put("frame_count", p.frameCount)
            obj.put("custom_name", p.customName)
            p.thumbPath?.let { obj.put("thumb", it) }
            p.transform?.let { t ->
                val v = JSONArray()
                v.put(t.scaleRatio.toDouble())
                v.put(t.cxRatio.toDouble())
                v.put(t.cyRatio.toDouble())
                obj.put("transform", v)
            }
            val vis = JSONArray()
            p.visible.forEach { vis.put(it) }
            obj.put("visible", vis)
            arr.put(obj)
        }
        context.getSharedPreferences("frame_tracer_settings", Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    /** 按 uri 去重插入，最新排最前，保留置顶、自定义名与缩略图 */
    fun upsert(context: Context, project: RecentProject) {
        val all = load(context)
        val old = all.firstOrNull { it.uri == project.uri }
        val merged = project.copy(
            name = if (old?.customName == true) old.name else project.name,
            customName = old?.customName ?: project.customName,
            pinned = old?.pinned ?: project.pinned,
            thumbPath = project.thumbPath ?: old?.thumbPath
        )
        val next = all.filterNot { it.uri == project.uri }.toMutableList()
        next.add(0, merged)
        save(context, next)
    }

    /** 后台生成缩略图后仅更新该字段，不覆盖其他状态 */
    fun updateThumb(context: Context, uri: String, thumbPath: String) {
        save(context, load(context).map { if (it.uri == uri) it.copy(thumbPath = thumbPath) else it })
    }

    fun remove(context: Context, uri: String) {
        save(context, load(context).filterNot { it.uri == uri })
    }

    fun rename(context: Context, uri: String, name: String) {
        save(context, load(context).map {
            if (it.uri == uri) it.copy(name = name, customName = true, updatedAt = System.currentTimeMillis()) else it
        })
    }

    fun togglePin(context: Context, uri: String) {
        save(context, load(context).map { if (it.uri == uri) it.copy(pinned = !it.pinned) else it })
    }

    /** 从帧文件低采样保存项目缩略图（应在 Dispatchers.IO 调用） */
    fun saveThumbFromFile(context: Context, uri: String, framePath: String): String? {
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 3; inPreferredConfig = Bitmap.Config.RGB_565 }
            val small = BitmapFactory.decodeFile(framePath, opts) ?: return null
            val result = saveThumb(context, uri, small)
            small.recycle()
            result
        } catch (_: Throwable) { null }
    }

    /** 把当前帧保存为项目缩略图，返回缓存路径 */
    fun saveThumb(context: Context, uri: String, bmp: Bitmap): String? {
        return try {
            val dir = File(context.cacheDir, "thumbs")
            if (!dir.exists()) dir.mkdirs()
            val key = Math.abs(uri.hashCode()).toString()
            val file = File(dir, "$key.jpg")
            val small = if (maxOf(bmp.width, bmp.height) > 420) {
                val ratio = 420f / maxOf(bmp.width, bmp.height)
                Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt().coerceAtLeast(1),
                    (bmp.height * ratio).toInt().coerceAtLeast(1), true)
            } else bmp
            FileOutputStream(file).use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (small !== bmp) small.recycle()
            file.absolutePath
        } catch (_: Throwable) { null }
    }

    fun displayOrder(list: List<RecentProject>): List<RecentProject> =
        list.sortedWith(compareByDescending<RecentProject> { it.pinned }.thenByDescending { it.updatedAt })

    fun relativeTime(ts: Long): String {
        if (ts <= 0L) return "刚刚"
        val diff = System.currentTimeMillis() - ts
        return when {
            diff < 60_000L -> "刚刚"
            diff < 3_600_000L -> "${diff / 60_000L} 分钟前"
            diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
            diff < 172_800_000L -> "昨天"
            else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
        }
    }
}
