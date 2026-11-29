package com.timesync.autoclicker.util

import android.content.Context
import com.timesync.autoclicker.model.RunMode
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("timesync_v3_prefs", Context.MODE_PRIVATE)

    fun saveConfig(config: TimesyncConfig) {
        prefs.edit()
            .putString("targetApp", config.targetApp.name)
            .putString("runMode", config.runMode.name)
            .putString("targetTimeText", config.targetTimeText)
            .putLong("clockOffsetMs", config.clockOffsetMs)
            .putLong("t1CorrectionMs", config.t1CorrectionMs)
            .putLong("t1ToT2DelayMs", config.t1ToT2DelayMs)
            .putLong("repeatIntervalMs", config.repeatIntervalMs)
            .putInt("gotchaMaxMinutes", config.gotchaMaxMinutes)
            .putBoolean("puzzleEnabled", config.puzzleEnabled)
            .putBoolean("autoStopOnPayment", config.autoStopOnPayment)
            .putInt("t1X", config.t1X)
            .putInt("t1Y", config.t1Y)
            .putInt("t2X", config.t2X)
            .putInt("t2Y", config.t2Y)
            .putInt("puzzleStartX", config.puzzleStartX)
            .putInt("puzzleEndX", config.puzzleEndX)
            .putInt("puzzleY", config.puzzleY)
            .apply()
    }

    fun loadConfig(): TimesyncConfig {
        val appName = prefs.getString("targetApp", TargetApp.SHOPEE_LITE.name) ?: TargetApp.SHOPEE_LITE.name
        val modeName = prefs.getString("runMode", RunMode.WAR.name) ?: RunMode.WAR.name
        val targetApp = runCatching { TargetApp.valueOf(appName) }.getOrDefault(TargetApp.SHOPEE_LITE)
        val runMode = runCatching { RunMode.valueOf(modeName) }.getOrDefault(RunMode.WAR)

        return TimesyncConfig(
            targetApp = targetApp,
            runMode = runMode,
            targetTimeText = prefs.getString("targetTimeText", "12:00:00:000") ?: "12:00:00:000",
            clockOffsetMs = prefs.getLong("clockOffsetMs", 0L),
            t1CorrectionMs = prefs.getLong("t1CorrectionMs", -35L),
            t1ToT2DelayMs = prefs.getLong("t1ToT2DelayMs", 120L),
            repeatIntervalMs = prefs.getLong("repeatIntervalMs", 180L),
            gotchaMaxMinutes = prefs.getInt("gotchaMaxMinutes", 10),
            puzzleEnabled = prefs.getBoolean("puzzleEnabled", true),
            autoStopOnPayment = prefs.getBoolean("autoStopOnPayment", true),
            t1X = prefs.getInt("t1X", 540),
            t1Y = prefs.getInt("t1Y", 1850),
            t2X = prefs.getInt("t2X", 820),
            t2Y = prefs.getInt("t2Y", 2100),
            puzzleStartX = prefs.getInt("puzzleStartX", 240),
            puzzleEndX = prefs.getInt("puzzleEndX", 780),
            puzzleY = prefs.getInt("puzzleY", 1280)
        )
    }

    fun updateCoordinates(t1X: Int, t1Y: Int, t2X: Int, t2Y: Int) {
        prefs.edit()
            .putInt("t1X", t1X)
            .putInt("t1Y", t1Y)
            .putInt("t2X", t2X)
            .putInt("t2Y", t2Y)
            .apply()
    }
}
