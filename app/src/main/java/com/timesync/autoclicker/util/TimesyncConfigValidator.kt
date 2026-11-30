package com.timesync.autoclicker.util

import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig

/**
 * Validates user-controlled values before a session is armed.
 * Keep this independent from Android APIs so the rules are covered by JVM tests.
 */
object TimesyncConfigValidator {
    private val targetTimePattern = Regex("\\d{2}:\\d{2}:\\d{2}:\\d{3}")

    fun validate(config: TimesyncConfig, startGotchaAfterWar: Boolean = false): String? {
        if (!targetTimePattern.matches(config.targetTimeText)) {
            return "Format jam target harus HH:mm:ss:SSS."
        }
        val timeParts = config.targetTimeText.split(":").mapNotNull { it.toIntOrNull() }
        if (timeParts.size != 4 || timeParts[0] !in 0..23 ||
            timeParts[1] !in 0..59 || timeParts[2] !in 0..59 || timeParts[3] !in 0..999
        ) {
            return "Jam target di luar rentang yang valid."
        }
        if (config.t1ToT2DelayMs !in 30L..900L) {
            return "Jeda T1 ke T2 harus 30–900 ms."
        }
        if (config.repeatIntervalMs !in 80L..2_000L) {
            return "Interval WAR harus 80–2.000 ms."
        }
        if (config.gotchaMaxMinutes !in 1..60) {
            return "Durasi GOTCHA harus 1–60 menit."
        }
        if (config.t1X < 0 || config.t1Y < 0 || config.t2X < 0 || config.t2Y < 0) {
            return "Koordinat marker tidak boleh negatif."
        }
        if (startGotchaAfterWar && config.targetApp != TargetApp.SHOPEE) {
            return "WAR + GOTCHA hanya didukung untuk Shopee."
        }
        return null
    }
}
