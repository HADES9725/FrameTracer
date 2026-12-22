package com.hades.frametracer

import android.app.Activity
import android.app.Dialog
import android.view.LayoutInflater
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

/** 库首页与描摹工作台共用的 Miuix 设置弹层 */
fun Activity.showSettingsDialog(onPlayFpsSaved: (Int) -> Unit = {}) {
    val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
    val prefs = getSharedPreferences("frame_tracer_settings", Activity.MODE_PRIVATE)

    val seek = view.findViewById<MiSlider>(R.id.playFpsSeek)
    val value = view.findViewById<TextView>(R.id.playFpsValue)
    val segTheme = view.findViewById<MiSegmented>(R.id.segTheme)
    val swGlass = view.findViewById<MiSwitch>(R.id.swGlass)
    val swMotion = view.findViewById<MiSwitch>(R.id.swMotion)
    val swFive = view.findViewById<MiSwitch>(R.id.swFiveFinger)
    val swFour = view.findViewById<MiSwitch>(R.id.swFourSwipe)
    val swFloat = view.findViewById<MiSwitch>(R.id.swFloating)

    segTheme.labels = listOf("跟随系统", "浅色", "深色")
    segTheme.selectedIndex = ThemePrefs.mode(this)

    val fps = prefs.getInt("play_fps", 12).coerceIn(1, 60)
    seek.max = 59
    seek.setProgressQuiet(fps - 1)
    value.text = "$fps fps"
    seek.valueFormatter = { "${it + 1} fps" }
    seek.onValueChangeListener = { value.text = "${it + 1} fps" }

    swGlass.setCheckedQuiet(ThemePrefs.glassEnabled(this))
    swMotion.setCheckedQuiet(ThemePrefs.motionEnabled(this))
    swFive.setCheckedQuiet(prefs.getBoolean("five_finger", true))
    swFour.setCheckedQuiet(prefs.getBoolean("four_swipe", true))
    swFloat.setCheckedQuiet(prefs.getBoolean("floating", true))

    // 画板底色预览（与 TraceView 共用 CanvasBgPainter，所见即所得）
    val bgPreviews = listOf(
        R.id.previewTheme to CanvasBgMode.THEME,
        R.id.previewBlack to CanvasBgMode.BLACK,
        R.id.previewGray to CanvasBgMode.GRAY,
        R.id.previewGrid to CanvasBgMode.GRID,
        R.id.previewChecker to CanvasBgMode.CHECKER
    )
    var chosenBg = CanvasBgMode.read(this)
    fun refreshBgSelection() {
        bgPreviews.forEach { (id, mode) ->
            view.findViewById<CanvasBgPreview>(id).picked = mode == chosenBg
        }
    }
    bgPreviews.forEach { (id, mode) ->
        val p = view.findViewById<CanvasBgPreview>(id)
        p.mode = mode
        p.setOnClickListener { chosenBg = mode; refreshBgSelection() }
    }
    refreshBgSelection()

    listOf(
        R.id.rowGlass to swGlass,
        R.id.rowMotion to swMotion,
        R.id.rowFive to swFive,
        R.id.rowFour to swFour,
        R.id.rowFloat to swFloat
    ).forEach { (rowId, sw) ->
        view.findViewById<android.view.View>(rowId).setOnClickListener { sw.isChecked = !sw.isChecked }
    }

    val saveBtn = view.findViewById<Button>(R.id.dialogSave)
    val cancelBtn = view.findViewById<Button>(R.id.dialogCancel)
    // 整棵设置树统一挂 Miuix 按压反馈（行 / 色板 / 按钮全部有按压缩放与高光）
    view.applyGlassPressToTree()

    val dialog = Dialog(this, R.style.Theme_FrameTracer_Dialog)
    dialog.setContentView(view)
    cancelBtn.setOnClickListener { dialog.dismiss() }
    saveBtn.setOnClickListener {
        val newMode = segTheme.selectedIndex
        val themeChanged = newMode != ThemePrefs.mode(this)
        prefs.edit()
            .putInt("play_fps", seek.progress + 1)
            .putBoolean("liquid_glass", swGlass.isChecked)
            .putBoolean("rich_motion", swMotion.isChecked)
            .putBoolean("five_finger", swFive.isChecked)
            .putBoolean("four_swipe", swFour.isChecked)
            .putBoolean("floating", swFloat.isChecked)
            .putString(CanvasBgMode.PREF_KEY, chosenBg.key)
            .apply()
        if (themeChanged) ThemePrefs.setMode(this, newMode)
        onPlayFpsSaved(seek.progress + 1)
        Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
        dialog.dismiss()
    }
    GlassMotion.animateDialog(view, dialog)
}
