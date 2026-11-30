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
import com.timesync.autoclicker.util.TimesyncConfigValidator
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

        fun publishExternalStatus(message: String) {
            currentStatusText = message
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var activeSessionToken: Long = 0L
    private var puzzleAttempts: Int = 0
    private var lastPuzzleAttemptMs: Long = 0L
    private var gotchaDeadlineElapsedMs: Long = 0L
    private var lastT2TapElapsedMs: Long = 0L
    private var t2PopupRetryUsed: Boolean = false
    private var consecutiveFailedDispatches: Int = 0
    @Volatile private var activeTargetPackage: String? = null
    @Volatile private var activeConfig: TimesyncConfig? = null

    // Penanda halaman pembayaran akhir (bukan halaman checkout "Buat Pesanan").
    // Gunakan kombinasi beberapa penanda agar tidak berhenti pada ringkasan checkout.
    // High-confidence markers are sufficient on their own. More generic labels
    // require a combination so checkout summaries do not trigger a false stop.
    private val strongPaymentScreenMarkers = listOf(
        "bayar dalam",
        "virtual account",
        "no. rekening",
        "nomor rekening",
        "jatuh tempo",
        "kode pembayaran",
        "payment code",
        "payment due",
        "batas waktu pembayaran"
    )
    private val supportingPaymentScreenMarkers = listOf(
        "transfer bank",
        "metode pembayaran",
        "rincian pembayaran",
        "payment method"
    )

    private val priceChangedKeywords = listOf(
        "harga berubah", "harga telah berubah", "perubahan harga",
        "harga produk berubah", "price changed", "price has changed"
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
        event ?: return
        if (!isRunning) return
        val config = activeConfig ?: return
        val root = rootInActiveWindow ?: run {
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return
        }
        try {
            val foregroundPackage = root.packageName?.toString()
            if (foregroundPackage != activeTargetPackage) {
                stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
                return
            }

            if (config.puzzleEnabled && isShopeePackage(foregroundPackage)) {
                handlePuzzleMonitoring(root)
                if (!isRunning) return
            }

            if (detectPaymentScreen(root)) {
                triggerVibration(shortPulse = true)
                stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
                return
            }

            if (isShopeeWarFlow(config) && !t2PopupRetryUsed && lastT2TapElapsedMs > 0L &&
                SystemClock.elapsedRealtime() - lastT2TapElapsedMs <= 2_000L &&
                detectPriceChangedPopup(root)
            ) {
                t2PopupRetryUsed = true
                dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat())
                currentStatusText = "POPUP HARGA TERDETEKSI • T2 DIULANG SEKALI"
            }
        } finally {
            root.recycle()
        }


    }

    fun startWarSession(config: TimesyncConfig, startGotchaAfterWar: Boolean = false): Boolean {
        stopAutomation("VALIDASI START")
        TimesyncConfigValidator.validate(config, startGotchaAfterWar)?.let {
            currentStatusText = "START DITOLAK • $it"
            return false
        }
        if (!TimeSyncManager.isSyncReady) {
            currentStatusText = "START DITOLAK • SINKRONISASI NTP KEDALUWARSA / BELUM ADA"
            return false
        }
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "START DITOLAK • BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            return false
        }
        val targetEpochMs = try {
            TimeSyncManager.computeTargetEpochMs(config.targetTimeText, config.t1CorrectionMs)
        } catch (error: IllegalArgumentException) {
            currentStatusText = "START DITOLAK • ${error.message ?: "FORMAT JAM TIDAK VALID"}"
            return false
        }

        activeTargetPackage = config.targetApp.packageName
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        t2PopupRetryUsed = false
        lastT2TapElapsedMs = 0L
        consecutiveFailedDispatches = 0
        val token = activeSessionToken
        currentStatusText = if (startGotchaAfterWar) "WAR TERJADWAL → GOTCHA AKTIF" else "START → ${config.targetTimeText}"

        if (isShopeeWarFlow(config)) {
            scheduleShopeeWarWindow(config, token, targetEpochMs, startGotchaAfterWar)
        } else {
            val scheduler = object : Runnable {
                override fun run() {
                    if (!isRunning || token != activeSessionToken) return
                    if (!isTargetStillForeground()) return
                    val remaining = targetEpochMs - TimeSyncManager.currentWibEpochMs()
                    when {
                        remaining > 50L -> handler.postDelayed(this, if (remaining > 500L) 100L else 10L)
                        remaining > 0L -> handler.postDelayed(this, 1L)
                        else -> {
                            currentStatusText = "WAR EXECUTING!"
                            runWarClickLoop(config, token)
                        }
                    }
                }
            }
            handler.post(scheduler)
        }
        return true
    }

    fun startGotchaSession(config: TimesyncConfig): Boolean {
        stopAutomation("VALIDASI GOTCHA")
        TimesyncConfigValidator.validate(config)?.let {
            currentStatusText = "GOTCHA DITOLAK • $it"
            return false
        }
        if (!isConfiguredTargetForeground(config)) {
            currentStatusText = "GOTCHA DITOLAK • BUKA ${config.targetApp.displayName} TERLEBIH DAHULU"
            return false
        }
        activeTargetPackage = config.targetApp.packageName
        activeConfig = config
        activeSessionToken = SystemClock.elapsedRealtime()
        isRunning = true
        puzzleAttempts = 0
        t2PopupRetryUsed = false
        lastT2TapElapsedMs = 0L
        consecutiveFailedDispatches = 0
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
        return true
    }

    private fun isShopeeWarFlow(config: TimesyncConfig): Boolean =
        config.targetApp.name == "SHOPEE"

    /**
     * Alur Shopee yang disepakati: T1 satu kali pada detik 00, lalu T2
     * pada detik 00 sampai 05. Tidak ada klik kedua buta; popup harga harus
     * terdeteksi lewat accessibility tree terlebih dahulu.
     */
    private fun scheduleShopeeWarWindow(config: TimesyncConfig, token: Long, targetEpochMs: Long, startGotchaAfterWar: Boolean) {
        val delayUntilTarget = (targetEpochMs - TimeSyncManager.currentWibEpochMs()).coerceAtLeast(0L)
        val t2Offset = config.t1ToT2DelayMs.coerceIn(30L, 900L)

        handler.postDelayed({
            if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return@postDelayed
            currentStatusText = "WAR • T1 REFRESH"
            dispatchTap(config.t1X.toFloat(), config.t1Y.toFloat())
        }, delayUntilTarget)

        for (second in 0..5) {
            val offset = delayUntilTarget + second * 1_000L + t2Offset
            handler.postDelayed({
                if (!isRunning || token != activeSessionToken || !isTargetStillForeground()) return@postDelayed
                currentStatusText = "WAR • T2 DETIK ${second.toString().padStart(2, '0')}"
                lastT2TapElapsedMs = SystemClock.elapsedRealtime()
                dispatchTap(config.t2X.toFloat(), config.t2Y.toFloat())
            }, offset)
        }

        handler.postDelayed({
            if (isRunning && token == activeSessionToken) {
                if (startGotchaAfterWar) {
                    currentStatusText = "WAR SELESAI • MEMULAI GOTCHA"
                    startGotchaSession(config.copy(runMode = com.timesync.autoclicker.model.RunMode.GOTCHA))
                } else {
                    stopAutomation("WAR SELESAI • T1 + T2 DETIK 00–05")
                }
            }
        }, delayUntilTarget + 5_000L + t2Offset + 1_000L)
    }

    private fun detectPriceChangedPopup(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        var found = false
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || found) return
            val value = ((node.text?.toString() ?: "") + " " +
                (node.contentDescription?.toString() ?: "")).lowercase()
            if (priceChangedKeywords.any { value.contains(it) }) {
                found = true
                return
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    child.recycle()
                }
            }
        }
        walk(root, 0)
        return found
    }

    private fun runWarClickLoop(config: TimesyncConfig, token: Long) {
        // Start the stale-UI window when execution begins, not while waiting for
        // a target time that may be minutes or hours in the future.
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

    private fun handlePuzzleMonitoring(root: AccessibilityNodeInfo) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPuzzleAttemptMs < 250L) return

        val scan = PuzzleSolverEngine.scanWindowForPuzzle(
            rootNode = root,
            fallbackStartX = 0f,
            fallbackEndX = 0f,
            fallbackY = 0f
        )
        if (!scan.detected) return

        lastPuzzleAttemptMs = now
        puzzleAttempts++
        // STOP TOTAL: remove semua runnable dan aksi tertunda; CAPTCHA diselesaikan manual.
        triggerVibration(shortPulse = false)
        stopAutomation("PUZZLE SHOPEE TERDETEKSI - STOP TOTAL")
    }

    private fun isShopeePackage(packageName: String?): Boolean =
        packageName == "com.shopee.id"

    private fun detectPaymentScreen(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val visibleText = StringBuilder()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16) return
            node.text?.toString()?.let { visibleText.append(' ').append(it.lowercase()) }
            node.contentDescription?.toString()?.let { visibleText.append(' ').append(it.lowercase()) }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    child.recycle()
                }
            }
        }
        walk(root, 0)
        val screenText = visibleText.toString()
        val hasStrongPaymentMarker = strongPaymentScreenMarkers.any { screenText.contains(it) }
        val supportingMarkerCount = supportingPaymentScreenMarkers.count { screenText.contains(it) }
        // A single high-confidence payment instruction stops immediately;
        // generic checkout/payment labels need at least two supporting signals.
        // "Buat Pesanan" or price text alone never triggers STOP.
        return hasStrongPaymentMarker || supportingMarkerCount >= 2
    }

    /**
     * Re-check the active screen immediately before EVERY dispatched gesture.
     * Scheduled T2 callbacks must not rely only on a previously delivered
     * accessibility event: the checkout/payment/puzzle screen may have changed
     * between two scheduled taps.
     */
    private fun guardBeforeGesture(): Boolean {
        if (!isRunning) return false
        val config = activeConfig ?: run {
            stopAutomation("AUTO-STOP: KONFIGURASI SESI HILANG")
            return false
        }
        val root = rootInActiveWindow ?: run {
            stopAutomation("AUTO-STOP: JENDELA TARGET TIDAK TERSEDIA")
            return false
        }
        try {
            val foregroundPackage = root.packageName?.toString()
            if (foregroundPackage != activeTargetPackage) {
                stopAutomation("AUTO-STOP: APLIKASI TARGET BERUBAH")
                return false
            }
            if (detectPaymentScreen(root)) {
                triggerVibration(shortPulse = true)
                stopAutomation("AUTO-STOP: HALAMAN PEMBAYARAN")
                return false
            }
            if (config.puzzleEnabled && isShopeePackage(foregroundPackage) &&
                PuzzleSolverEngine.scanWindowForPuzzle(
                    rootNode = root,
                    fallbackStartX = 0f,
                    fallbackEndX = 0f,
                    fallbackY = 0f
                ).detected
            ) {
                triggerVibration(shortPulse = false)
                stopAutomation("PUZZLE SHOPEE TERDETEKSI - STOP TOTAL")
                return false
            }
            return true
        } finally {
            root.recycle()
        }
    }

    private fun recordGestureDispatch(accepted: Boolean) {
        if (accepted) {
            consecutiveFailedDispatches = 0
            return
        }
        consecutiveFailedDispatches++
        currentStatusText = "GESTUR DITOLAK • $consecutiveFailedDispatches/4"
        if (consecutiveFailedDispatches >= 4) {
            stopAutomation("AUTO-STOP: SISTEM MENOLAK 4 GESTUR")
        }
    }

    private fun dispatchTap(x: Float, y: Float) {
        if (!guardBeforeGesture()) return
        val path = Path().apply { moveTo(x, y) }
        dispatchPath(path, 18L)
    }

    private fun dispatchSwipePath(path: Path, durationMs: Long) {
        if (!guardBeforeGesture()) return
        dispatchPath(path, durationMs)
    }

    private fun dispatchPath(path: Path, durationMs: Long) {
        val token = activeSessionToken
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                if (isRunning && token == activeSessionToken) recordGestureDispatch(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                if (isRunning && token == activeSessionToken) recordGestureDispatch(false)
            }
        }
        val accepted = dispatchGesture(gesture, callback, handler)
        if (!accepted) recordGestureDispatch(false)
    }

    private fun isConfiguredTargetForeground(config: TimesyncConfig): Boolean {
        val root = rootInActiveWindow ?: return false
        return try {
            root.packageName?.toString() == config.targetApp.packageName
        } finally {
            root.recycle()
        }
    }

    private fun isTargetStillForeground(): Boolean {
        if (!isRunning) return false
        val expected = activeTargetPackage
        val root = rootInActiveWindow
        val actual = try {
            root?.packageName?.toString()
        } finally {
            root?.recycle()
        }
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
