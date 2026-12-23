package com.hades.frametracer

import android.app.Dialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class CanvasPreset(val name: String, val transform: TransformSnapshot)


class FrameAdapter(
    private val thumbs: MutableList<Bitmap>,
    private val visible: MutableList<Boolean>,
    private val currentIndexProvider: () -> Int,
    private val onToggle: (Int) -> Unit
) : RecyclerView.Adapter<FrameAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.thumb)
        val mask: View = view.findViewById(R.id.hiddenMask)
        val mark: TextView = view.findViewById(R.id.hiddenMark)
        val currentBar: View = view.findViewById(R.id.currentBar)
        val indexText: TextView = view.findViewById(R.id.frameIndex)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_frame, parent, false)
        v.applyPressEffect(0.94f)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.thumb.setImageBitmap(thumbs[position])
        val vis = visible[position]
        holder.mask.visibility = if (vis) View.GONE else View.VISIBLE
        holder.mark.visibility = if (vis) View.GONE else View.VISIBLE
        val isCurrent = position == currentIndexProvider()
        if (isCurrent) {
            if (holder.currentBar.visibility != View.VISIBLE) {
                holder.currentBar.visibility = View.VISIBLE
                holder.currentBar.alpha = 0f
                holder.currentBar.scaleX = 0.35f
                holder.currentBar.animate().alpha(1f).scaleX(1f).setDuration(240)
                    .setInterpolator(SpringInterpolator(240, 0.58f)).start()
            }
        } else {
            holder.currentBar.animate().cancel()
            holder.currentBar.visibility = View.GONE
        }
        holder.indexText.text = "$position"
        holder.itemView.setOnClickListener { onToggle(position) }
    }

    override fun getItemCount(): Int = thumbs.size
}

class MainActivity : AppCompatActivity() {

    private lateinit var traceView: TraceView
    private lateinit var topBar: View
    private lateinit var bottomBar: LiquidGlassLayout
    private lateinit var timeline: RecyclerView
    private lateinit var statusText: TextView
    private lateinit var playBtn: Button
    private lateinit var lockBtn: Button
    private lateinit var mirrorBtn: Button
    private lateinit var fpsEdit: EditText
    private lateinit var playFpsEdit: EditText
    private lateinit var floatingBtn: FloatingMenuButton
    private lateinit var presetBtn: Button
    private lateinit var presetModeBtn: Button
    private lateinit var exitPresetBtn: Button
    private lateinit var resumeBtn: Button
    private lateinit var recentBtn: Button
    private lateinit var adapter: FrameAdapter
    private lateinit var prefs: SharedPreferences

    private val framePaths = mutableListOf<String>()

    companion object {
        private const val KEY_ACTIVE_URI = "ft_active_uri"
    }
    private val frameVisible = mutableListOf<Boolean>()
    private val thumbnails = mutableListOf<Bitmap>()
    private var currentIndex = 0
    private var isPlaying = false
    private var isLocked = false
    private var uiHidden = false
    private var mirrored = false
    private var activePresetName: String? = null
    private var transformLocked = false
    private var currentVideoUri: Uri? = null
    private var pendingTransform: TransformSnapshot? = null
    private var isLoading = false
    private var lastRecordAt = 0L

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private var loadJob: Job? = null
    private var extractJob: Job? = null
    private val handler = Handler(Looper.getMainLooper())

    private val playRunnable = object : Runnable {
        override fun run() {
            if (isPlaying && frameVisible.isNotEmpty()) {
                nextVisibleFrame()
                handler.postDelayed(this, 1000L / readPlayFps())
            }
        }
    }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) extractFrames(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemePrefs.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("frame_tracer_settings", MODE_PRIVATE)

        traceView = findViewById(R.id.traceView)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        timeline = findViewById(R.id.timeline)
        // 平板横屏：控制条不再拉满全宽，收成限宽居中的悬浮玻璃岛（LiquidGlassLayout 自绘圆角 24dp）
        bottomBar.maxWidthDp = 920f
        bottomBar.cornerRadiusDp = 24f
        (topBar as? LiquidGlassLayout)?.let { it.maxWidthDp = 920f; it.cornerRadiusDp = 24f }
        findViewById<LiquidGlassLayout?>(R.id.topDock1)?.cornerRadiusDp = 26f
        findViewById<LiquidGlassLayout?>(R.id.topDock2)?.cornerRadiusDp = 26f
        statusText = findViewById(R.id.statusText)
        playBtn = findViewById(R.id.playBtn)
        lockBtn = findViewById(R.id.lockBtn)
        mirrorBtn = findViewById(R.id.mirrorBtn)
        fpsEdit = findViewById(R.id.fpsEdit)
        playFpsEdit = findViewById(R.id.playFpsEdit)
        floatingBtn = findViewById(R.id.floatingBtn)
        presetBtn = findViewById(R.id.presetBtn)
        presetModeBtn = findViewById(R.id.presetModeBtn)
        exitPresetBtn = findViewById(R.id.exitPresetBtn)
        resumeBtn = findViewById(R.id.resumeBtn)
        recentBtn = findViewById(R.id.recentBtn)

        adapter = FrameAdapter(thumbnails, frameVisible, { currentIndex }) { pos -> toggleFrameVisible(pos) }
        timeline.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = this@MainActivity.adapter
        }
        timeline.visibility = View.GONE

        traceView.onToggleUiListener = { toggleUiHidden() }
        traceView.onSwipeFrameListener = { dir -> if (dir > 0) nextVisibleFrame() else prevVisibleFrame() }

        findViewById<Button>(R.id.importBtn).setOnClickListener { picker.launch(arrayOf("video/*", "image/*")) }
        playBtn.setOnClickListener { togglePlay() }
        findViewById<Button>(R.id.prevBtn).setOnClickListener { prevVisibleFrame() }
        findViewById<Button>(R.id.nextBtn).setOnClickListener { nextVisibleFrame() }
        lockBtn.setOnClickListener { setLocked(!isLocked) }
        findViewById<Button>(R.id.resetBtn).setOnClickListener {
            if (transformLocked) {
                Toast.makeText(this, "请先点「编辑」再复位", Toast.LENGTH_SHORT).show()
            } else {
                traceView.resetTransform()
            }
        }
        findViewById<Button>(R.id.brightBtn).setOnClickListener { setMaxBrightness() }
        findViewById<Button>(R.id.settingsBtn).setOnClickListener {
            showSettingsDialog { playFpsEdit.setText(it.toString()); applyPrefsToView() }
        }
        findViewById<View>(R.id.backLibraryBtn).setOnClickListener { backToLibrary() }
        mirrorBtn.setOnClickListener {
            mirrored = !mirrored
            mirrorBtn.text = if (mirrored) "镜像开" else "镜像"
            showFrame(currentIndex)
            recordRecentProject()
        }
        presetBtn.setOnClickListener { showPresetDialog() }
        presetModeBtn.setOnClickListener { setTransformLocked(!transformLocked) }
        exitPresetBtn.setOnClickListener { exitPresetMode() }
        resumeBtn.setOnClickListener { resumeLastProject() }
        recentBtn.setOnClickListener { showRecentDialog() }

        // 悬浮菜单键：上下拖动调位置；单击隐藏界面（隐藏/锁定状态下不响应单击防误触）；双击恢复界面/解除锁定
        floatingBtn.onSingleTapListener = {
            if (isLocked || uiHidden) {
                Toast.makeText(this, "双击菜单按钮恢复界面", Toast.LENGTH_SHORT).show()
            } else {
                toggleUiHidden()
            }
        }
        floatingBtn.onDoubleTapListener = {
            if (isLocked) setLocked(false) else if (uiHidden) toggleUiHidden()
        }
        floatingBtn.onDragEndListener = { ratio ->
            prefs.edit().putFloat("floating_y_ratio", ratio).apply()
        }
        (floatingBtn.parent as? View)?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            restoreFloatingButtonPosition()
        }

        // Miuix 按压反馈：所有按钮 + 悬浮键（缩略图由 RecyclerView 单独处理）
        applyPressEffectTo(
            findViewById(R.id.importBtn), playBtn,
            findViewById(R.id.prevBtn), findViewById(R.id.nextBtn),
            lockBtn, findViewById(R.id.resetBtn), findViewById(R.id.brightBtn),
            findViewById(R.id.settingsBtn), mirrorBtn, floatingBtn,
            presetBtn, presetModeBtn, exitPresetBtn, resumeBtn, recentBtn,
            findViewById(R.id.backLibraryBtn)
        )

        loadSettings()
        applyPrefsToView()
        refreshBars()
        enterImmersive()
        if (savedInstanceState == null) {
            handleIntent(intent)
        } else {
            // 深浅色切换 / 旋转会重建 Activity：自动接回刚才的项目（位置、隐藏帧、当前帧都已写入最近项目）
            val keptUri = savedInstanceState.getString(KEY_ACTIVE_URI)
            val p = loadRecentProjects().firstOrNull { it.uri == keptUri }
            if (p != null) loadRecentProject(p)
        }
        if (loadRecentProjects().isNotEmpty() && currentVideoUri == null) {
            setStatus("点「上次」一键恢复上次项目 · 或「最近」查看历史")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        currentVideoUri?.let { outState.putString(KEY_ACTIVE_URI, it.toString()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val importStr = intent.getStringExtra("import_uri")
        val projectUri = intent.getStringExtra("project_uri")
        val shouldRestore = intent.getBooleanExtra("restore", false)
        intent.removeExtra("import_uri")
        intent.removeExtra("project_uri")
        intent.removeExtra("restore")
        extractJob?.cancel()
        val importUri = importStr?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (importUri != null) {
            extractFrames(importUri)
            return
        }
        if (projectUri != null && shouldRestore) {
            val p = loadRecentProjects().firstOrNull { it.uri == projectUri }
            if (p != null) {
                loadRecentProject(p)
            } else {
                val uri = runCatching { Uri.parse(projectUri) }.getOrNull()
                if (uri != null) {
                    Toast.makeText(this, "项目记录已失效，正在重新拆帧…", Toast.LENGTH_SHORT).show()
                    extractFrames(uri)
                }
            }
        }
    }

    private fun backToLibrary() {
        recordRecentProject(force = true)
        stopPlayback()
        val intent = Intent(this, LibraryActivity::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
        GlassMotion.backActivity(this)
        finish()
    }

    // ---------- 设置持久化 ----------
    private fun loadSettings() {
        playFpsEdit.setText(prefs.getInt("play_fps", 12).toString())
    }

    private fun applyPrefsToView() {
        traceView.fiveFingerEnabled = prefs.getBoolean("five_finger", true)
        traceView.fourFingerSwipeEnabled = prefs.getBoolean("four_swipe", true)
        traceView.canvasBg = CanvasBgMode.read(this)
        updateFloatingVisibility()
        restoreFloatingButtonPosition()
    }

    /** 设置里可隐藏悬浮键；但锁定/隐藏界面时始终保留它，否则没有恢复入口 */
    private fun updateFloatingVisibility() {
        val show = isLocked || uiHidden || prefs.getBoolean("floating", true)
        floatingBtn.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** 恢复悬浮键记住的竖直位置（按父容器高度归一化） */
    private fun restoreFloatingButtonPosition() {
        val parent = floatingBtn.parent as? View ?: return
        if (parent.height <= 0) return
        val btnH = if (floatingBtn.height > 0) floatingBtn.height
        else floatingBtn.layoutParams?.height ?: return
        if (btnH <= 0) return
        val ratio = prefs.getFloat("floating_y_ratio", 0.5f)
        val margin = 8f * resources.displayMetrics.density
        val avail = ((parent.height - btnH) / 2f - margin).coerceAtLeast(0f)
        floatingBtn.translationY = ((ratio - 0.5f) * parent.height).coerceIn(-avail, avail)
    }

    private fun readFps(): Int = fpsEdit.text.toString().toIntOrNull()?.coerceIn(1, 60) ?: 12
    private fun readPlayFps(): Int = playFpsEdit.text.toString().toIntOrNull()?.coerceIn(1, 60) ?: 12

    private fun setStatus(text: String) {
        statusText.text = text
    }

    /** 没有帧时收起缩略图轨道，底栏保持轻巧；有帧时展开 */
    private fun updateTimelineVisibility() {
        val hasFrames = framePaths.isNotEmpty()
        timeline.visibility = if (hasFrames) View.VISIBLE else View.GONE
    }

    private fun extractFrames(uri: Uri, restore: RecentProject? = null) {
        stopPlayback()
        isLoading = true
        extractJob?.cancel()
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {}
        activePresetName = null
        prefs.edit().remove("active_preset").apply()
        pendingTransform = null
        transformLocked = false
        traceView.setTransformLocked(false)
        updatePresetModeBtn()
        traceView.resetTransform()
        val fps = restore?.fps ?: readFps()
        extractJob = scope.launch(Dispatchers.IO) {
            val mime = try { contentResolver.getType(uri) } catch (_: Exception) { null }
            if (mime?.startsWith("image/") == true) {
                val dir = File(cacheDir, "frames")
                if (dir.exists()) dir.listFiles()?.forEach { it.delete() }
                dir.mkdirs()
                withContext(Dispatchers.Main) {
                    framePaths.clear()
                    frameVisible.clear()
                    thumbnails.clear()
                    adapter.notifyDataSetChanged()
                    updateTimelineVisibility()
                    currentVideoUri = uri
                    setStatus("正在载入图片…")
                }
                val src = try {
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                } catch (_: Exception) { null }
                if (src != null) {
                    val scaled = scaleToMax(src, 1280)
                    if (scaled !== src) src.recycle()
                    val file = File(dir, "f_0.jpg")
                    FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    val thumb = scaleToMax(scaled, 140)
                    withContext(Dispatchers.Main) {
                        framePaths.add(file.absolutePath)
                        frameVisible.add(true)
                        thumbnails.add(thumb)
                        adapter.notifyItemInserted(0)
                        pendingTransform = restore?.transform
                        mirrored = restore?.mirrored ?: false
                        mirrorBtn.text = if (mirrored) "镜像开" else "镜像"
                        activePresetName = restore?.activePresetName
                        if (activePresetName != null) {
                            prefs.edit().putString("active_preset", activePresetName).apply()
                        }
                        setTransformLocked(restore?.transformLocked ?: false)
                        showFrame(0)
                        setStatus("完成 · 1 张图片 · 调好位置后点「锁定」或「位置」")
                        updateTimelineVisibility()
                        isLoading = false
                        recordRecentProject()
                    }
                    scaled.recycle()
                } else {
                    withContext(Dispatchers.Main) {
                        isLoading = false
                        setStatus("图片读取失败")
                        Toast.makeText(this@MainActivity, "图片读取失败", Toast.LENGTH_SHORT).show()
                    }
                }
                isLoading = false
                return@launch
            }
            val retriever = MediaMetadataRetriever()
            try {
                withContext(Dispatchers.Main) {
                    setStatus(if (restore != null) "正在恢复项目…" else "正在拆帧…")
                }
                retriever.setDataSource(this@MainActivity, uri)
                val durationMs = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L
                val total = (durationMs / 1000f * fps).toInt().coerceIn(1, 600)

                val dir = File(cacheDir, "frames")
                if (dir.exists()) dir.listFiles()?.forEach { it.delete() }
                dir.mkdirs()

                withContext(Dispatchers.Main) {
                    framePaths.clear()
                    frameVisible.clear()
                    thumbnails.clear()
                    adapter.notifyDataSetChanged()
                    updateTimelineVisibility()
                    currentVideoUri = uri
                }

                for (i in 0 until total) {
                    if (!isActive) break
                    val timeUs = i * 1_000_000L / fps
                    val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    if (raw != null) {
                        val scaled = scaleToMax(raw, 1280)
                        if (scaled !== raw) raw.recycle()
                        val file = File(dir, "f_$i.jpg")
                        FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                        val thumb = scaleToMax(scaled, 140)
                        withContext(Dispatchers.Main) {
                            framePaths.add(file.absolutePath)
                            frameVisible.add(true)
                            thumbnails.add(thumb)
                            adapter.notifyItemInserted(framePaths.size - 1)
                            setStatus("拆帧中 ${i + 1}/$total")
                        }
                        scaled.recycle()
                    }
                }
                withContext(Dispatchers.Main) {
                    isLoading = false
                    updateTimelineVisibility()
                    if (restore != null) {
                        fpsEdit.setText(restore.fps.toString())
                        playFpsEdit.setText(restore.playFps.toString())
                        mirrored = restore.mirrored
                        mirrorBtn.text = if (mirrored) "镜像开" else "镜像"
                        while (frameVisible.size < framePaths.size) frameVisible.add(true)
                        for (i in frameVisible.indices) {
                            frameVisible[i] = restore.visible.getOrElse(i) { true }
                        }
                        adapter.notifyDataSetChanged()
                        pendingTransform = restore.transform
                        val idx = restore.currentIndex.coerceIn(0, framePaths.size - 1)
                        activePresetName = restore.activePresetName
                        if (activePresetName != null) {
                            prefs.edit().putString("active_preset", activePresetName).apply()
                        }
                        setTransformLocked(restore.transformLocked)
                        if (framePaths.isNotEmpty()) showFrame(idx)
                        setStatus("已恢复「${restore.name}」· ${framePaths.size} 帧")
                        Toast.makeText(this@MainActivity, "已恢复「${restore.name}」", Toast.LENGTH_SHORT).show()
                        recordRecentProject()
                    } else {
                        setStatus("完成 · ${framePaths.size} 帧 · 点缩略图可隐藏")
                        if (framePaths.isNotEmpty()) showFrame(0)
                        recordRecentProject()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setStatus("拆帧失败：${e.message}")
                    Toast.makeText(this@MainActivity, "拆帧失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                isLoading = false
                try { retriever.release() } catch (_: Exception) {}
            }
        }
    }

    private fun scaleToMax(src: Bitmap, max: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= max) return src
        val ratio = max.toFloat() / longest
        val nw = (src.width * ratio).toInt().coerceAtLeast(1)
        val nh = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    private fun showFrame(index: Int) {
        if (index !in framePaths.indices) return
        val old = currentIndex
        currentIndex = index
        // 连播时不做逐帧列表重绑与轨道滚动，避免 12fps 播放被 RecyclerView 布局拖卡
        if (old != index && !isPlaying) {
            if (old in framePaths.indices) adapter.notifyItemChanged(old)
            adapter.notifyItemChanged(index)
            scrollTimelineTo(index, smooth = true)
        }
        val path = framePaths[index]
        val mirror = mirrored
        loadJob?.cancel()
        loadJob = scope.launch(Dispatchers.IO) {
            var bmp = BitmapFactory.decodeFile(path)
            if (bmp != null && mirror) {
                val m = Matrix()
                m.setScale(-1f, 1f, bmp.width / 2f, bmp.height / 2f)
                val flipped = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, false)
                if (flipped !== bmp) bmp.recycle()
                bmp = flipped
            }
            withContext(Dispatchers.Main) {
                traceView.setBitmap(bmp, keepTransform = true)
                pendingTransform?.let { snap ->
                    traceView.applySnapshot(snap)
                    pendingTransform = null
                }
                if (!isPlaying) adapter.notifyDataSetChanged()
            }
        }
    }

    /** 缩略图轨道跟着当前帧滚：手动切帧平滑滚，连播时直接跳防抖 */
    private fun scrollTimelineTo(index: Int, smooth: Boolean) {
        val target = (index - 1).coerceAtLeast(0)
        timeline.post {
            if (timeline.visibility != View.VISIBLE) return@post
            val lm = timeline.layoutManager as? LinearLayoutManager ?: return@post
            if (smooth) timeline.smoothScrollToPosition(target)
            else lm.scrollToPositionWithOffset(target, 0)
        }
    }

    private fun nextVisibleFrame() {
        if (frameVisible.isEmpty()) return
        var idx = currentIndex
        for (step in 1..frameVisible.size) {
            idx = (idx + 1) % frameVisible.size
            if (frameVisible[idx]) { showFrame(idx); return }
        }
    }

    private fun prevVisibleFrame() {
        if (frameVisible.isEmpty()) return
        var idx = currentIndex
        val size = frameVisible.size
        for (step in 1..size) {
            idx = (idx - 1 + size) % size
            if (frameVisible[idx]) { showFrame(idx); return }
        }
    }

    private fun toggleFrameVisible(pos: Int) {
        if (pos !in frameVisible.indices) return
        frameVisible[pos] = !frameVisible[pos]
        adapter.notifyItemChanged(pos)
        setStatus("第 $pos 帧已${if (frameVisible[pos]) "显示" else "隐藏"}")
        recordRecentProject()
    }

    private fun togglePlay() {
        if (isPlaying) {
            stopPlayback()
        } else {
            if (framePaths.isEmpty()) {
                Toast.makeText(this, "请先导入视频", Toast.LENGTH_SHORT).show()
                return
            }
            isPlaying = true
            playBtn.text = "暂停"
            handler.post(playRunnable)
        }
    }

    private fun stopPlayback() {
        val wasPlaying = isPlaying
        isPlaying = false
        playBtn.text = "播放"
        handler.removeCallbacks(playRunnable)
        // 暂停后把缩略图轨道同步回当前帧（连播期间跳过了逐帧刷新）
        if (wasPlaying) {
            adapter.notifyDataSetChanged()
            scrollTimelineTo(currentIndex, smooth = false)
        }
    }

    private fun refreshBars(animate: Boolean = false) {
        val hide = isLocked || uiHidden
        updateFloatingVisibility()
        if (!animate) {
            topBar.animate().cancel()
            bottomBar.animate().cancel()
            topBar.visibility = if (hide) View.GONE else View.VISIBLE
            bottomBar.visibility = if (hide) View.GONE else View.VISIBLE
            topBar.alpha = 1f
            bottomBar.alpha = 1f
            topBar.translationY = 0f
            bottomBar.translationY = 0f
            GlassMotion.breathe(floatingBtn, hide)
            return
        }
        GlassMotion.showBars(!hide, topBar, bottomBar)
        GlassMotion.breathe(floatingBtn, hide)
    }

    private fun toggleUiHidden() {
        uiHidden = !uiHidden
        if (!uiHidden && isLocked) isLocked = false
        traceView.setLocked(isLocked)
        lockBtn.text = if (isLocked) "解锁" else "锁定"
        stopPlayback()
        refreshBars(animate = true)
        if (uiHidden) {
            setMaxBrightness()
            enterImmersive()
            Toast.makeText(this, "UI 已隐藏 · 双击菜单按钮恢复", Toast.LENGTH_LONG).show()
        } else {
            resetBrightness()
            setStatus("UI 已显示 · ${framePaths.size} 帧")
        }
    }

    private fun setLocked(value: Boolean) {
        if (value && framePaths.isEmpty()) {
            Toast.makeText(this, "请先导入视频", Toast.LENGTH_SHORT).show()
            return
        }
        isLocked = value
        uiHidden = false
        stopPlayback()
        traceView.setLocked(value)
        lockBtn.text = if (value) "解锁" else "锁定"
        refreshBars(animate = true)
        if (value) {
            setMaxBrightness()
            enterImmersive()
            Toast.makeText(this, "已锁定 · 双击菜单按钮解锁", Toast.LENGTH_LONG).show()
        } else {
            resetBrightness()
            setStatus("已解锁 · ${framePaths.size} 帧")
        }
    }

    private fun setMaxBrightness() {
        val lp = window.attributes
        lp.screenBrightness = 1.0f
        window.attributes = lp
    }

    /** 退出锁定 / 隐藏界面时把窗口亮度交还给系统，不长期霸占最高亮度 */
    private fun resetBrightness() {
        val lp = window.attributes
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun enterImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
    }

    // ---------- 画布位置预设 ----------
    private fun loadPresets(): MutableList<CanvasPreset> {
        val raw = prefs.getString("canvas_presets", "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return mutableListOf()
        val result = mutableListOf<CanvasPreset>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name", "")
            val values = obj.optJSONArray("values") ?: continue
            if (name.isNotEmpty() && values.length() == 3) {
                result.add(CanvasPreset(name, TransformSnapshot(
                    values.getDouble(0).toFloat(),
                    values.getDouble(1).toFloat(),
                    values.getDouble(2).toFloat()
                )))
            }
        }
        return result
    }

    private fun savePresets(list: List<CanvasPreset>) {
        val arr = JSONArray()
        list.forEach { p ->
            val obj = JSONObject()
            obj.put("name", p.name)
            val v = JSONArray()
            v.put(p.transform.scaleRatio.toDouble())
            v.put(p.transform.cxRatio.toDouble())
            v.put(p.transform.cyRatio.toDouble())
            obj.put("values", v)
            arr.put(obj)
        }
        prefs.edit().putString("canvas_presets", arr.toString()).apply()
    }

    private fun setTransformLocked(value: Boolean) {
        transformLocked = value
        traceView.setTransformLocked(value)
        updatePresetModeBtn()
        val label = activePresetName ?: "画布"
        setStatus(
            if (value) "$label · 使用中（位置/缩放已锁定，可切帧播放）"
            else "$label · 编辑中（可拖动缩放，点「使用」锁定）"
        )
        recordRecentProject()
    }

    private fun updatePresetModeBtn() {
        if (activePresetName == null) {
            presetModeBtn.visibility = View.GONE
            exitPresetBtn.visibility = View.GONE
        } else {
            val wasHidden = presetModeBtn.visibility != View.VISIBLE
            presetModeBtn.visibility = View.VISIBLE
            exitPresetBtn.visibility = View.VISIBLE
            presetModeBtn.text = if (transformLocked) "编辑" else "使用"
            presetModeBtn.setBackgroundResource(
                if (transformLocked) R.drawable.bg_glass_btn else R.drawable.bg_glass_btn_accent
            )
            presetModeBtn.setTextColor(
                if (transformLocked) getColor(R.color.os_content_primary) else getColor(R.color.os_on_secondary)
            )
            if (wasHidden) {
                GlassMotion.popIn(presetModeBtn, 40)
                GlassMotion.popIn(exitPresetBtn, 80)
            } else {
                GlassMotion.bounce(presetModeBtn, 0.92f)
            }
        }
    }

    /** 彻底退出位置模式，回到自由画布（不重置当前位置） */
    private fun exitPresetMode() {
        activePresetName = null
        prefs.edit().remove("active_preset").apply()
        setTransformLocked(false)
        updatePresetModeBtn()
        setStatus("已退出位置 · 可自由调整画布")
        Toast.makeText(this, "已退出位置模式", Toast.LENGTH_SHORT).show()
        recordRecentProject()
    }

    private fun loadPreset(p: CanvasPreset) {
        if (!traceView.hasContent()) {
            Toast.makeText(this, "请先导入视频", Toast.LENGTH_SHORT).show()
            return
        }
        activePresetName = p.name
        prefs.edit().putString("active_preset", p.name).apply()
        traceView.applySnapshot(p.transform)
        setTransformLocked(true)
        Toast.makeText(this, "已载入「${p.name}」· 点「退出位置」可退出", Toast.LENGTH_LONG).show()
    }

    private fun promptPresetName(defaultName: String, onConfirm: (String) -> Unit) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_rename, null)
        val edit = view.findViewById<EditText>(R.id.renameEdit)
        val okBtn = view.findViewById<Button>(R.id.renameOk)
        val cancelBtn = view.findViewById<Button>(R.id.renameCancel)
        edit.setText(defaultName)
        edit.setSelection(defaultName.length)
        okBtn.applyPressEffect()
        cancelBtn.applyPressEffect()

        val dialog = MiuixDialog(this, view)
        cancelBtn.setOnClickListener { dialog.dismiss() }
        okBtn.setOnClickListener {
            val typed = edit.text.toString().trim()
            if (typed.isEmpty()) {
                Toast.makeText(this, "名字不能为空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            dialog.dismiss()
            onConfirm(typed)
        }
        GlassMotion.animateDialog(view, dialog)
        edit.requestFocus()
    }

    private fun saveCurrentPosition(onSaved: () -> Unit = {}) {
        val snap = traceView.snapshot()
        if (snap == null) {
            Toast.makeText(this, "请先导入视频", Toast.LENGTH_SHORT).show()
            return
        }
        val all = loadPresets()
        var n = 1
        while (all.any { it.name == "位置$n" }) n++
        promptPresetName("位置$n") { name ->
            val list = loadPresets().toMutableList()
            if (list.any { it.name == name }) {
                Toast.makeText(this, "已存在同名位置「$name」", Toast.LENGTH_SHORT).show()
                return@promptPresetName
            }
            list.add(CanvasPreset(name, snap))
            savePresets(list)
            activePresetName = name
            prefs.edit().putString("active_preset", name).apply()
            updatePresetModeBtn()
            setStatus("已保存「$name」· 点「使用」锁定画布，点「退出位置」退出")
            Toast.makeText(this, "已保存「$name」", Toast.LENGTH_SHORT).show()
            recordRecentProject()
            onSaved()
        }
    }

    private fun animateDialogIn(view: View, dialog: Dialog) {
        GlassMotion.animateDialog(view, dialog)
    }

    private fun showPresetDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_presets, null)
        val list = view.findViewById<LinearLayout>(R.id.presetList)
        val empty = view.findViewById<TextView>(R.id.presetEmpty)
        val closeBtn = view.findViewById<Button>(R.id.presetClose)
        val saveBtn = view.findViewById<Button>(R.id.presetSaveCurrent)
        val exitBtn = view.findViewById<Button>(R.id.presetExit)

        val dialog = MiuixDialog(this, view)

        fun render() {
            list.removeAllViews()
            val presets = loadPresets()
            empty.visibility = if (presets.isEmpty()) View.VISIBLE else View.GONE
            exitBtn.visibility = if (activePresetName != null) View.VISIBLE else View.GONE
            presets.forEachIndexed { idx, p ->
                val row = LayoutInflater.from(this).inflate(R.layout.item_preset, list, false)
                row.applyPressEffect(0.98f)
                val indexTv = row.findViewById<TextView>(R.id.presetIndex)
                val nameTv = row.findViewById<TextView>(R.id.presetName)
                val stateTv = row.findViewById<TextView>(R.id.presetState)
                val renameBtn = row.findViewById<Button>(R.id.presetRenameBtn)
                val updateBtn = row.findViewById<Button>(R.id.presetUpdateBtn)
                val deleteBtn = row.findViewById<Button>(R.id.presetDeleteBtn)
                renameBtn.applyPressEffect()
                updateBtn.applyPressEffect()
                deleteBtn.applyPressEffect()

                indexTv.text = "${idx + 1}"
                nameTv.text = p.name
                val isActive = p.name == activePresetName
                stateTv.text = when {
                    isActive && transformLocked -> "使用中 · 画布已锁定"
                    isActive -> "编辑中"
                    else -> "点击载入"
                }
                stateTv.setTextColor(
                    if (isActive) getColor(R.color.os_accent_on_container) else getColor(R.color.os_content_tertiary)
                )

                row.setOnClickListener { loadPreset(p); dialog.dismiss() }
                renameBtn.setOnClickListener {
                    promptPresetName(p.name) { newName ->
                        val all = loadPresets().toMutableList()
                        if (all.any { it.name == newName && it.name != p.name }) {
                            Toast.makeText(this, "已存在同名位置「$newName」", Toast.LENGTH_SHORT).show()
                            return@promptPresetName
                        }
                        val at = all.indexOfFirst { it.name == p.name }
                        if (at >= 0) {
                            all[at] = CanvasPreset(newName, p.transform)
                            savePresets(all)
                            if (activePresetName == p.name) {
                                activePresetName = newName
                                prefs.edit().putString("active_preset", newName).apply()
                                updatePresetModeBtn()
                            }
                            Toast.makeText(this, "已改名为「$newName」", Toast.LENGTH_SHORT).show()
                            recordRecentProject()
                            render()
                        }
                    }
                }
                updateBtn.setOnClickListener {
                    val snap = traceView.snapshot()
                    if (snap == null) {
                        Toast.makeText(this, "请先导入视频", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val all = loadPresets().toMutableList()
                    val at = all.indexOfFirst { it.name == p.name }
                    if (at >= 0) {
                        all[at] = CanvasPreset(p.name, snap)
                        savePresets(all)
                    }
                    Toast.makeText(this, "已更新「${p.name}」", Toast.LENGTH_SHORT).show()
                    recordRecentProject()
                    render()
                }
                deleteBtn.setOnClickListener {
                    savePresets(loadPresets().filterNot { it.name == p.name })
                    if (activePresetName == p.name) {
                        activePresetName = null
                        prefs.edit().remove("active_preset").apply()
                        setTransformLocked(false)
                        updatePresetModeBtn()
                    }
                    Toast.makeText(this, "已删除「${p.name}」", Toast.LENGTH_SHORT).show()
                    render()
                }

                list.addView(row)
                if (idx < presets.size - 1) {
                    val div = View(this)
                    div.layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1
                    ).apply { marginStart = 60 }
                    div.setBackgroundColor(getColor(R.color.os_divider))
                    list.addView(div)
                }
            }
        }

        closeBtn.applyPressEffect()
        saveBtn.applyPressEffect()
        exitBtn.applyPressEffect()
        closeBtn.setOnClickListener { dialog.dismiss() }
        saveBtn.setOnClickListener { saveCurrentPosition { render() } }
        exitBtn.setOnClickListener { exitPresetMode(); dialog.dismiss() }

        render()
        animateDialogIn(view, dialog)
    }

    // ---------- 最近项目缓存（最多 8 条，交由 ProjectStore 与库页共享） ----------
    private fun loadRecentProjects(): MutableList<RecentProject> = ProjectStore.load(this)
    private fun saveRecentProjects(list: List<RecentProject>) = ProjectStore.save(this, list)

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    /** 记录/更新当前项目到缓存（按 uri 去重，最新的排最前，最多 8 条） */
    private fun recordRecentProject(force: Boolean = false) {
        if (isLoading) return
        val uri = currentVideoUri ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastRecordAt < 500L) return
        lastRecordAt = now
        val uriStr = uri.toString()
        val name = queryDisplayName(uri) ?: uri.lastPathSegment ?: "未命名视频"
        val snap = traceView.snapshot()
        val old = loadRecentProjects().firstOrNull { it.uri == uriStr }
        val project = RecentProject(
            uri = uriStr,
            name = if (old?.customName == true) old.name else name,
            fps = readFps(),
            playFps = readPlayFps(),
            mirrored = mirrored,
            activePresetName = activePresetName,
            transform = snap,
            transformLocked = transformLocked,
            currentIndex = currentIndex,
            visible = frameVisible.toList(),
            updatedAt = now,
            thumbPath = null,
            frameCount = framePaths.size,
            customName = old?.customName ?: false
        )
        ProjectStore.upsert(this, project)
        val framePath = framePaths.getOrNull(currentIndex)
        if (framePath != null) {
            scope.launch(Dispatchers.IO) {
                val thumb = ProjectStore.saveThumbFromFile(this@MainActivity, uriStr, framePath)
                if (thumb != null) withContext(Dispatchers.Main) {
                    ProjectStore.updateThumb(this@MainActivity, uriStr, thumb)
                }
            }
        }
    }

    private fun resumeLastProject() {
        val list = loadRecentProjects()
        if (list.isEmpty()) {
            Toast.makeText(this, "还没有缓存的项目，先导入一个视频吧", Toast.LENGTH_SHORT).show()
            return
        }
        loadRecentProject(list.first())
    }

    private fun loadRecentProject(p: RecentProject) {
        val uri = runCatching { Uri.parse(p.uri) }.getOrNull()
        if (uri == null) {
            Toast.makeText(this, "项目路径无效，请重新导入", Toast.LENGTH_SHORT).show()
            return
        }
        val readable = try {
            contentResolver.openInputStream(uri)?.use { true } ?: false
        } catch (_: Exception) { false }
        if (!readable) {
            Toast.makeText(this, "「${p.name}」已失效，请重新导入视频", Toast.LENGTH_LONG).show()
            return
        }
        extractFrames(uri, p)
    }

    private fun showRecentDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_recent, null)
        val list = view.findViewById<LinearLayout>(R.id.recentList)
        val empty = view.findViewById<TextView>(R.id.recentEmpty)
        val closeBtn = view.findViewById<Button>(R.id.recentClose)
        val dialog = MiuixDialog(this, view)

        fun render() {
            list.removeAllViews()
            val projects = loadRecentProjects()
            empty.visibility = if (projects.isEmpty()) View.VISIBLE else View.GONE
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            projects.forEachIndexed { idx, p ->
                val row = LayoutInflater.from(this).inflate(R.layout.item_recent, list, false)
                row.applyPressEffect(0.98f)
                val indexTv = row.findViewById<TextView>(R.id.recentIndex)
                val nameTv = row.findViewById<TextView>(R.id.recentName)
                val infoTv = row.findViewById<TextView>(R.id.recentInfo)
                val loadBtn = row.findViewById<Button>(R.id.recentLoadBtn)
                val deleteBtn = row.findViewById<Button>(R.id.recentDeleteBtn)
                loadBtn.applyPressEffect()
                deleteBtn.applyPressEffect()

                indexTv.text = if (idx == 0) "上次" else "${idx + 1}"
                nameTv.text = p.name
                val presetInfo = p.activePresetName?.let { " · $it" } ?: ""
                infoTv.text = "${fmt.format(Date(p.updatedAt))} · 拆帧 ${p.fps}fps · 第 ${p.currentIndex + 1} 帧$presetInfo"
                loadBtn.text = if (p.uri == currentVideoUri?.toString()) "恢复" else "载入"

                row.setOnClickListener { loadRecentProject(p); dialog.dismiss() }
                loadBtn.setOnClickListener { loadRecentProject(p); dialog.dismiss() }
                deleteBtn.setOnClickListener {
                    saveRecentProjects(loadRecentProjects().filterNot { it.uri == p.uri })
                    Toast.makeText(this, "已移除「${p.name}」", Toast.LENGTH_SHORT).show()
                    render()
                }

                list.addView(row)
                if (idx < projects.size - 1) {
                    val div = View(this)
                    div.layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1
                    ).apply { marginStart = 60 }
                    div.setBackgroundColor(getColor(R.color.os_divider))
                    list.addView(div)
                }
            }
        }

        closeBtn.applyPressEffect()
        closeBtn.setOnClickListener { dialog.dismiss() }
        render()
        animateDialogIn(view, dialog)
    }

    override fun onResume() {
        super.onResume()
        if (isLocked || uiHidden) setMaxBrightness()
    }

    override fun onPause() {
        super.onPause()
        recordRecentProject(force = true)
        // 退到后台先把最高亮度归还系统；回来时若仍锁定再恢复全亮
        resetBrightness()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopPlayback()
        GlassMotion.breathe(floatingBtn, false)
        job.cancel()
    }
}
