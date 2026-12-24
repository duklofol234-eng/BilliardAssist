package com.billiard.assist.data

import android.content.Context
import android.graphics.Color
import com.billiard.assist.engine.TableBounds

/**
 * Хранилище настроек оверлея и сохранённой калибровки стола.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()

    /** Толщина основных направляющих линий в пикселях */
    var lineWidth: Float
        get() = prefs.getFloat(KEY_LINE_WIDTH, DEFAULT_LINE_WIDTH)
        set(value) = prefs.edit().putFloat(KEY_LINE_WIDTH, value.coerceIn(4f, 28f)).apply()

    /** Индекс цветовой схемы повышенной контрастности */
    var colorPresetIndex: Int
        get() = prefs.getInt(KEY_COLOR_PRESET, 0)
        set(value) = prefs.edit().putInt(KEY_COLOR_PRESET, value.mod(COLOR_PRESETS.size)).apply()

    val primaryLineColor: Int
        get() = COLOR_PRESETS[colorPresetIndex.coerceIn(0, COLOR_PRESETS.lastIndex)]

    fun saveTableBounds(bounds: TableBounds) {
        prefs.edit()
            .putBoolean(KEY_HAS_CALIBRATION, true)
            .putFloat(KEY_TABLE_LEFT, bounds.left)
            .putFloat(KEY_TABLE_TOP, bounds.top)
            .putFloat(KEY_TABLE_RIGHT, bounds.right)
            .putFloat(KEY_TABLE_BOTTOM, bounds.bottom)
            .putFloat(KEY_BALL_RADIUS, bounds.ballRadius)
            .apply()
    }

    fun loadTableBounds(): TableBounds? {
        if (!prefs.getBoolean(KEY_HAS_CALIBRATION, false)) return null
        val left = prefs.getFloat(KEY_TABLE_LEFT, 0f)
        val top = prefs.getFloat(KEY_TABLE_TOP, 0f)
        val right = prefs.getFloat(KEY_TABLE_RIGHT, 0f)
        val bottom = prefs.getFloat(KEY_TABLE_BOTTOM, 0f)
        val radius = prefs.getFloat(KEY_BALL_RADIUS, 24f)

        if (right <= left + 50f || bottom <= top + 50f) return null
        return TableBounds(left, top, right, bottom, radius)
    }

    companion object {
        private const val PREFS_NAME = "billiard_assist_prefs"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        private const val KEY_LINE_WIDTH = "line_width"
        private const val KEY_COLOR_PRESET = "color_preset"
        private const val KEY_HAS_CALIBRATION = "has_calibration"
        private const val KEY_TABLE_LEFT = "table_left"
        private const val KEY_TABLE_TOP = "table_top"
        private const val KEY_TABLE_RIGHT = "table_right"
        private const val KEY_TABLE_BOTTOM = "table_bottom"
        private const val KEY_BALL_RADIUS = "ball_radius"

        const val DEFAULT_LINE_WIDTH = 10f

        /** Контрастные цвета для слабого зрения: неоново-зелёный, ярко-жёлтый, белый, бирюзовый */
        val COLOR_PRESETS = listOf(
            Color.parseColor("#39FF14"),
            Color.parseColor("#FFFF00"),
            Color.parseColor("#FFFFFF"),
            Color.parseColor("#00FFFF")
        )
    }
}
