package com.timesync.app.data

import android.content.Context
import android.graphics.Rect

enum class TargetAppPreset(
    val packageName: String,
    val label: String
) {
    SHOPEE_LITE("com.shopee.lite.id", "Shopee Lite"),
    SHOPEE("com.shopee.id", "Shopee"),
    TOKOPEDIA("com.tokopedia.tkpd", "Tokopedia");

    companion object {
        fun fromPackage(pkg: String): TargetAppPreset =
            entries.firstOrNull { it.packageName == pkg } ?: SHOPEE_LITE
    }
}

data class PresetConfig(
    val preset: TargetAppPreset,
    val t1X: Float,
    val t1Y: Float,
    val t2X: Float,
    val t2Y: Float,
    val t1CorrectionMs: Long,
    val targetHour: Int,
    val targetMinute: Int,
    val targetSecond: Int,
    val enableGotchaMicroJitter: Boolean,
    val buttonBounds: Rect
)

class PresetRepository(context: Context) {
    private val prefs = context.getSharedPreferences("timesync_presets_v1", Context.MODE_PRIVATE)

    fun load(preset: TargetAppPreset): PresetConfig {
        val p = preset.packageName
        val left = prefs.getInt("${p}_rect_l", 300)
        val top = prefs.getInt("${p}_rect_t", 1700)
        val right = prefs.getInt("${p}_rect_r", 780)
        val bottom = prefs.getInt("${p}_rect_b", 1860)

        return PresetConfig(
            preset = preset,
            t1X = prefs.getFloat("${p}_t1_x", 540f),
            t1Y = prefs.getFloat("${p}_t1_y", 1780f),
            t2X = prefs.getFloat("${p}_t2_x", 540f),
            t2Y = prefs.getFloat("${p}_t2_y", 1560f),
            t1CorrectionMs = prefs.getLong("${p}_t1_corr_ms", 0L),
            targetHour = prefs.getInt("${p}_target_h", 12),
            targetMinute = prefs.getInt("${p}_target_m", 0),
            targetSecond = prefs.getInt("${p}_target_s", 0),
            enableGotchaMicroJitter = prefs.getBoolean("${p}_gotcha_jitter", true),
            buttonBounds = Rect(left, top, right, bottom)
        )
    }

    fun save(config: PresetConfig) {
        val p = config.preset.packageName
        prefs.edit()
            .putFloat("${p}_t1_x", config.t1X)
            .putFloat("${p}_t1_y", config.t1Y)
            .putFloat("${p}_t2_x", config.t2X)
            .putFloat("${p}_t2_y", config.t2Y)
            .putLong("${p}_t1_corr_ms", config.t1CorrectionMs)
            .putInt("${p}_target_h", config.targetHour)
            .putInt("${p}_target_m", config.targetMinute)
            .putInt("${p}_target_s", config.targetSecond)
            .putBoolean("${p}_gotcha_jitter", config.enableGotchaMicroJitter)
            .putInt("${p}_rect_l", config.buttonBounds.left)
            .putInt("${p}_rect_t", config.buttonBounds.top)
            .putInt("${p}_rect_r", config.buttonBounds.right)
            .putInt("${p}_rect_b", config.buttonBounds.bottom)
            .apply()
    }

    fun getSelectedPreset(): TargetAppPreset {
        val pkg = prefs.getString("selected_preset_pkg", TargetAppPreset.SHOPEE_LITE.packageName)
            ?: TargetAppPreset.SHOPEE_LITE.packageName
        return TargetAppPreset.fromPackage(pkg)
    }

    fun setSelectedPreset(preset: TargetAppPreset) {
        prefs.edit().putString("selected_preset_pkg", preset.packageName).apply()
    }
}
