package com.hades.frametracer

import android.app.Dialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Procreate / Photoshop 式启动库：继续上次 · 最近打开推荐 · 项目存储库 */
class LibraryActivity : AppCompatActivity() {

    private lateinit var heroSection: View
    private lateinit var heroCard: LiquidGlassLayout
    private lateinit var heroThumb: ImageView
    private lateinit var heroName: TextView
    private lateinit var heroInfo: TextView
    private lateinit var recentSection: View
    private lateinit var recentRow: LinearLayout
    private lateinit var projectGrid: LinearLayout
    private lateinit var emptyState: View
    private lateinit var libraryCount: TextView
    private lateinit var themeBtn: ImageButton

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())
    private var currentHero: RecentProject? = null
    private var firstRender = true

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val intent = Intent(this, MainActivity::class.java).putExtra("import_uri", uri.toString())
            startActivity(intent)
            GlassMotion.enterActivity(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemePrefs.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)

        heroSection = findViewById(R.id.heroSection)
        heroCard = findViewById(R.id.heroCard)
        heroThumb = findViewById(R.id.heroThumb)
        heroName = findViewById(R.id.heroName)
        heroInfo = findViewById(R.id.heroInfo)
        recentSection = findViewById(R.id.recentSection)
        recentRow = findViewById(R.id.recentRow)
        projectGrid = findViewById(R.id.projectGrid)
        emptyState = findViewById(R.id.emptyState)
        libraryCount = findViewById(R.id.libraryCount)
        themeBtn = findViewById(R.id.themeBtn)

        val root = findViewById<View>(R.id.libraryRoot)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.isAppearanceLightStatusBars = !ThemePrefs.isDark(this)
        controller.isAppearanceLightNavigationBars = !ThemePrefs.isDark(this)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(0, (top + 12).coerceAtLeast(40), 0, 0)
            insets
        }

        themeBtn.applyPressEffect()
        findViewById<View>(R.id.librarySettingsBtn).applyPressEffect()
        findViewById<Button>(R.id.libraryImportBtn).applyPressEffect()
        findViewById<Button>(R.id.heroContinueBtn).applyPressEffect()
        findViewById<Button>(R.id.emptyImportBtn).applyPressEffect()

        updateThemeIcon()
        themeBtn.setOnClickListener {
            val next = when (ThemePrefs.mode(this)) {
                ThemePrefs.SYSTEM -> ThemePrefs.LIGHT
                ThemePrefs.LIGHT -> ThemePrefs.DARK
                else -> ThemePrefs.SYSTEM
            }
            ThemePrefs.setMode(this, next)
            updateThemeIcon()
            GlassMotion.bounce(themeBtn, 0.82f, 340L)
        }
        findViewById<View>(R.id.librarySettingsBtn).setOnClickListener {
            showSettingsDialog {
                // 播放帧率保存
            }
        }
        val importClick = View.OnClickListener { picker.launch(arrayOf("video/*", "image/*")) }
        findViewById<Button>(R.id.libraryImportBtn).setOnClickListener(importClick)
        findViewById<Button>(R.id.emptyImportBtn).setOnClickListener(importClick)

        heroCard.applyPressEffect(0.98f)
        val openHero = View.OnClickListener { currentHero?.let { openProject(it) } }
        heroCard.setOnClickListener(openHero)
        findViewById<Button>(R.id.heroContinueBtn).setOnClickListener(openHero)

        render(animate = true)
        animateEntrance()
    }

    private var firstResume = true

    override fun onResume() {
        super.onResume()
        // 首次 resume 紧跟 onCreate 的入场动画，跳过重建避免把 stagger 掐断
        if (firstResume) {
            firstResume = false
            return
        }
        render(animate = false)
    }

    override fun onDestroy() {
        scope.coroutineContext.cancel()
        super.onDestroy()
    }

    private fun updateThemeIcon() {
        themeBtn.setImageResource(
            when (ThemePrefs.mode(this)) {
                ThemePrefs.LIGHT -> R.drawable.ic_theme_light
                ThemePrefs.DARK -> R.drawable.ic_theme_dark
                else -> R.drawable.ic_theme_auto
            }
        )
    }

    private fun animateEntrance() {
        val header = findViewById<View>(R.id.headerGlass)
        GlassMotion.animateIn(header, 0, 14f)
        if (heroSection.visibility == View.VISIBLE) {
            GlassMotion.animateIn(heroSection, 60, 20f)
            GlassMotion.animateIn(recentSection, 150, 18f)
        }
        if (emptyState.visibility == View.VISIBLE) GlassMotion.popIn(emptyState, 80)
    }

    private fun render(animate: Boolean = false) {
        val all = ProjectStore.load(this)
        val recents = all.sortedByDescending { it.updatedAt }
        val library = ProjectStore.displayOrder(all)

        libraryCount.text = "${library.size} 个项目"
        val hasAny = all.isNotEmpty()
        emptyState.visibility = if (hasAny) View.GONE else View.VISIBLE
        heroSection.visibility = if (hasAny) View.VISIBLE else View.GONE
        heroCard.visibility = if (hasAny) View.VISIBLE else View.GONE
        recentSection.visibility = if (hasAny) View.VISIBLE else View.GONE
        findViewById<View>(R.id.recentScroller).visibility = if (hasAny) View.VISIBLE else View.GONE

        currentHero = recents.firstOrNull()
        currentHero?.let { p ->
            heroName.text = p.name
            heroInfo.text = buildInfo(p, withPreset = true)
            loadThumb(p.thumbPath, heroThumb)
        }

        recentRow.removeAllViews()
        recents.take(8).forEachIndexed { idx, p ->
            val v = LayoutInflater.from(this).inflate(R.layout.item_library_recent, recentRow, false)
            (v as LiquidGlassLayout).cornerRadiusDp = 20f
            v.applyPressEffect(0.96f)
            v.findViewById<ImageView>(R.id.recentThumb).let { loadThumb(p.thumbPath, it) }
            v.findViewById<TextView>(R.id.recentName).text = p.name
            v.findViewById<TextView>(R.id.recentInfo).text = ProjectStore.relativeTime(p.updatedAt)
            v.findViewById<TextView>(R.id.recentPin).visibility = if (p.pinned) View.VISIBLE else View.GONE
            v.setOnClickListener { openProject(p) }
            v.setOnLongClickListener { showProjectMenu(p); true }
            recentRow.addView(v)
            if (animate) GlassMotion.animateIn(v, 180 + idx * 35L, 14f)
        }

        projectGrid.removeAllViews()
        var row: LinearLayout? = null
        library.forEachIndexed { idx, p ->
            if (idx % 2 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                projectGrid.addView(row)
            }
            val card = LayoutInflater.from(this).inflate(R.layout.item_library_card, row, false)
            card.applyPressEffect(0.97f)
            card.findViewById<ImageView>(R.id.cardThumb).let { loadThumb(p.thumbPath, it) }
            card.findViewById<TextView>(R.id.cardName).text = p.name
            card.findViewById<TextView>(R.id.cardInfo).text = buildInfo(p, withPreset = false)
            card.findViewById<TextView>(R.id.cardPin).visibility = if (p.pinned) View.VISIBLE else View.GONE
            val menuBtn = card.findViewById<ImageView>(R.id.cardMenuBtn)
            menuBtn.applyPressEffect()
            menuBtn.setOnClickListener { showProjectMenu(p) }
            card.setOnClickListener { openProject(p) }
            card.setOnLongClickListener { showProjectMenu(p); true }
            row?.addView(card)
            if (animate) GlassMotion.animateIn(card, 220 + idx * 35L, 16f)
        }
    }

    private fun buildInfo(p: RecentProject, withPreset: Boolean): String {
        val parts = mutableListOf<String>()
        if (p.frameCount > 0) parts.add("${p.frameCount} 帧") else if (p.visible.isNotEmpty()) parts.add("${p.visible.size} 帧")
        parts.add(ProjectStore.relativeTime(p.updatedAt))
        if (withPreset && p.activePresetName != null) parts.add(p.activePresetName!!)
        return parts.joinToString(" · ")
    }

    private fun loadThumb(path: String?, target: ImageView) {
        if (path == null) {
            target.setImageDrawable(null)
            return
        }
        scope.launch(Dispatchers.IO) {
            val bmp = try { BitmapFactory.decodeFile(path) } catch (_: Exception) { null }
            withContext(Dispatchers.Main) { if (bmp != null) target.setImageBitmap(bmp) else target.setImageDrawable(null) }
        }
    }

    private fun openProject(p: RecentProject) {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra("project_uri", p.uri)
            .putExtra("restore", true)
        startActivity(intent)
        GlassMotion.enterActivity(this)
    }

    private fun showProjectMenu(p: RecentProject) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_project_menu, null)
        val dialog = MiuixDialog(this, view)

        view.findViewById<TextView>(R.id.menuTitle).text = p.name
        val pinBtn = view.findViewById<Button>(R.id.menuPin)
        pinBtn.text = if (p.pinned) "取消置顶" else "置顶项目"
        listOf(R.id.menuOpen, R.id.menuRename, R.id.menuPin, R.id.menuDelete, R.id.menuCancel)
            .forEach { view.findViewById<Button>(it).applyPressEffect() }

        view.findViewById<Button>(R.id.menuOpen).setOnClickListener { dialog.dismiss(); openProject(p) }
        view.findViewById<Button>(R.id.menuRename).setOnClickListener {
            dialog.dismiss()
            showRenameDialog(p)
        }
        pinBtn.setOnClickListener {
            ProjectStore.togglePin(this, p.uri)
            Toast.makeText(this, if (p.pinned) "已取消置顶" else "已置顶「${p.name}」", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
            render()
        }
        view.findViewById<Button>(R.id.menuDelete).setOnClickListener {
            ProjectStore.remove(this, p.uri)
            Toast.makeText(this, "已从存储库移除（原视频不受影响）", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
            render()
        }
        view.findViewById<Button>(R.id.menuCancel).setOnClickListener { dialog.dismiss() }
        GlassMotion.animateDialog(view, dialog)
    }

    private fun showRenameDialog(p: RecentProject) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_rename, null)
        val edit = view.findViewById<EditText>(R.id.renameEdit)
        val ok = view.findViewById<Button>(R.id.renameOk)
        val cancel = view.findViewById<Button>(R.id.renameCancel)
        edit.setText(p.name)
        edit.setSelection(p.name.length)
        ok.applyPressEffect(); cancel.applyPressEffect()
        val dialog = MiuixDialog(this, view)
        cancel.setOnClickListener { dialog.dismiss() }
        ok.setOnClickListener {
            val typed = edit.text.toString().trim()
            if (typed.isEmpty()) {
                Toast.makeText(this, "名字不能为空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            ProjectStore.rename(this, p.uri, typed)
            dialog.dismiss()
            render()
        }
        GlassMotion.animateDialog(view, dialog)
        edit.requestFocus()
    }
}
