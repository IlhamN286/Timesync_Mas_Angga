package com.timesync.autoclicker.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.autoclicker.engine.PuzzleSolverEngine
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import kotlin.random.Random

class TimesyncAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TimesyncAccessibilityService? = null
            private set

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var currentStatusText: String = "IDLE"
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var activeSessionToken: Long = 0L
    private var puzzleAttempts: Int = 0
    private var lastPuzzleAttemptMs: Long = 0L
    private var gotchaDeadlineElapsedMs: Long = 0L
    @Volatile private var activeTargetPackage: String? = null
    @Volatile private var activeConfig: TimesyncConfig? = null

    private val paymentKeywords = listOf(
        "metode pembayaran", "buat pesanan", "bayar sekarang",
        "total pembayaran", "pilih pembayaran", "rincian pembayaran", "konfirmasi pembayaran", "masukkan metode pembayaran"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        currentStatusText = "ENGINE SIAP"
    }

    override fun onDestroy() {
        stopAutomation("SERVICE MATI")
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
        stopAutomation("INTERUPSI SISTEM")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isRunning) return
        val config = activeConfig ?: return
        val root = rootInActiveWindow ?: run {
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return
        }
        val foregroundPackage = root.packageName?.toString()
        if (foregroundPackage != activeTargetPackage) {
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return
        }

        // 1. Cek Auto-Stop Halaman Pembayaran
        if (config.autoStopOnPayment && detectPaymentScreen(root)) {
            triggerVibration(shortPulse = true)
            stopAutomation("AUTO-STOP: PEMBAYARAN")
            return
        }

        // 2. Cek Mode Puzzle Shopee saat checkbox aktif
        if (config.puzzleEnabled) {
            handlePuzzleMonitoring(root, config)
        }
    }

    fun startWarSession(config: TimesyncConfig) {
        stopAutomation("RESET")
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            return
        }
        activeTargetPackage = config.targetApp.packageName
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        val token = activeSessionToken

        val targetEpochMs = try {
            TimeSyncManager.computeTargetEpochMs(config.targetTimeText, config.t1CorrectionMs)
        } catch (error: IllegalArgumentException) {
            currentStatusText = error.message ?: "FORMAT JAM TIDAK VALID"
            return
        }
        currentStatusText = "ARMED -> ${config.targetTimeText}"

        val scheduler = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken) return
                if (!isTargetStillForeground()) return
                val nowWib = TimeSyncManager.currentWibEpochMs()
                val remaining = targetEpochMs - nowWib

                when {
                    remaining > 50L -> {
                        val step = if (remaining > 500L) 100L else 10L
                        handler.postDelayed(this, step)
                    }
                    remaining > 0L -> {
                        handler.postDelayed(this, 1L)
                    }
                    else -> {
                        currentStatusText = "WAR EXECUTING!"
                        runWarClickLoop(config, token)
                    }
                }
            }
        }
        handler.post(scheduler)
    }

    fun startGotchaSession(config: TimesyncConfig) {
        stopAutomation("RESET")
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            return
        }
        activeTargetPackage = config.targetApp.packageName
        activeSessionToken = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        val token = activeSessionToken
        val maxDurationMs = config.gotchaMaxMinutes.coerceIn(1, 60) * 60_000L
        gotchaDeadlineElapsedMs = SystemClock.elapsedRealtime() + maxDurationMs
        currentStatusText = "GOTCHA! (${config.gotchaMaxMinutes}m)"

        var cycleCount = 0
        val gotchaLoop = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken) return
                if (!isTargetStillForeground()) return
                if (SystemClock.elapsedRealtime() >= gotchaDeadlineElapsedMs) {
                    triggerVibration(shortPulse = true)
                    stopAutomation("GOTCHA AUTO-STOP (${config.gotchaMaxMinutes}m)")
                    return
                }

                executeTargetSequence(config, token)
                cycleCount++

                // Ritme santai 180-320 ms + micro-pause berkala setiap 8 siklus
                val baseInterval = Random.nextLong(180L, 321L)
                val microPause = if (cycleCount % 8 == 0) Random.nextLong(220L, 420L) else 0L
                handler.postDelayed(this, baseInterval + microPause)
            }
        }
        handler.post(gotchaLoop)
    }

    private fun runWarClickLoop(config: TimesyncConfig, token: Long) {
        val intervalMs = config.repeatIntervalMs.coerceAtLeast(80L)
        val warLoop = object : Runnable {
            override fun run() {
                if (!isRunning || token != activeSessionToken) return
                if (!isTargetStillForeground()) return
                executeTargetSequence(config, token)
                handler.postDelayed(this, intervalMs)
            }
        }
        handler.post(warLoop)
    }

    private fun executeTargetSequence(config: TimesyncConfig, token: Long) {
        if (!isRunning || token != activeSessionToken) return
        // Klik T1 utama (Shopee Lite maupun multi-target selalu mulai dari T1)
        dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat())

        // Jika bukan mode 1-target Shopee Lite, lanjutkan klik T2 setelah jeda T1 -> T2
        if (!config.targetApp.singleTargetDefault) {
            val delayT2 = config.t1ToT2DelayMs.coerceAtLeast(30L)
            handler.postDelayed({
                if (isRunning && token == activeSessionToken) {
                    dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat())
                }
            }, delayT2)
        }
    }

    private fun handlePuzzleMonitoring(root: AccessibilityNodeInfo, config: TimesyncConfig) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPuzzleAttemptMs < 650L) return

        val scan = PuzzleSolverEngine.scanWindowForPuzzle(
            rootNode = root,
            fallbackStartX = config.puzzleStartX.toFloat(),
            fallbackEndX = config.puzzleEndX.toFloat(),
            fallbackY = config.puzzleY.toFloat()
        )

        if (!scan.detected) return
        lastPuzzleAttemptMs = now

        // Jika terlalu rumit atau gagal dikenali, atau sudah melewati batas percobaan -> STOP + GETAR
        if (!scan.confidenceHigh || puzzleAttempts >= 2) {
            triggerVibration(shortPulse = false)
            stopAutomation("PUZZLE FALLBACK: ${scan.reason}")
            return
        }

        puzzleAttempts++
        currentStatusText = "PUZZLE SWIPE #$puzzleAttempts..."
        val token = activeSessionToken
        val (preDelayMs, swipeDurationMs) = PuzzleSolverEngine.generateHumanTimings()

        handler.postDelayed({
            if (!isRunning || token != activeSessionToken) return@postDelayed
            val path = PuzzleSolverEngine.buildHumanSwipePath(
                scan.startX,
                scan.startY,
                scan.endX,
                scan.endY
            )
            dispatchSwipePath(path, swipeDurationMs)
        }, preDelayMs)
    }

    private fun detectPaymentScreen(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        var matched = false
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 12 || matched) return
            val combined = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")).lowercase()
            if (paymentKeywords.any { combined.contains(it) }) {
                matched = true
                return
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }
        walk(root, 0)
        return matched
    }

    private fun dispatchTap(x: Float, y: Float) {
        if (!isRunning || !isTargetStillForeground()) return
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 18L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSwipePath(path: Path, durationMs: Long) {
        if (!isRunning || !isTargetStillForeground()) return
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun isConfiguredTargetForeground(config: TimesyncConfig): Boolean =
        rootInActiveWindow?.packageName?.toString() == config.targetApp.packageName

    private fun isTargetStillForeground(): Boolean {
        if (!isRunning) return false
        val expected = activeTargetPackage
        val actual = rootInActiveWindow?.packageName?.toString()
        if (expected == null || actual != expected) {
            stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
            return false
        }
        return true
    }

    fun stopAutomation(reason: String = "STOPPED") {
        isRunning = false
        activeTargetPackage = null
        activeConfig = null
        activeSessionToken = -1L
        handler.removeCallbacksAndMessages(null)
        currentStatusText = reason
    }

    fun triggerVibration(shortPulse: Boolean) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return

        if (shortPulse) {
            vibrator.vibrate(VibrationEffect.createOneShot(250L, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            // Getaran ganda tegas saat Puzzle Fallback menyerahkan kendali ke pengguna
            val timings = longArrayOf(0L, 300L, 120L, 450L)
            val amplitudes = intArrayOf(0, 255, 0, 255)
            vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
        }
    }
}
