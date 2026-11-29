package com.timesync.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.timesync.app.time.DispatchPlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.random.Random

enum class ExecutionPhase { IDLE, PREWARM, WAR, GOTCHA }

class TimesyncAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TimesyncAccessibilityService? = null
            private set

        const val DEFAULT_STALE_UI_TIMEOUT_MS = 12_000L
        const val DEFAULT_MAX_CONSECUTIVE_FAILED_GESTURES = 4
    }

    private val allowedPackages = setOf(
        "com.shopee.lite.id",
        "com.shopee.id",
        "com.tokopedia.tkpd"
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var executionJob: Job? = null

    @Volatile
    private var currentForegroundPackage: String = ""

    @Volatile
    private var activeTargetPackage: String = ""

    @Volatile
    private var isPaymentScreenDetected: Boolean = false

    @Volatile
    private var lastUiEventElapsedMs: Long = 0L

    @Volatile
    private var consecutiveFailedDispatches: Int = 0

    @Volatile
    var phase: ExecutionPhase = ExecutionPhase.IDLE
        private set

    var onStatusChanged: ((phase: ExecutionPhase, detail: String) -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastUiEventElapsedMs = SystemClock.elapsedRealtime()
        onStatusChanged?.invoke(ExecutionPhase.IDLE, "Service Ready")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        lastUiEventElapsedMs = SystemClock.elapsedRealtime()

        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty() && pkg != packageName) {
            currentForegroundPackage = pkg
        }

        if (phase != ExecutionPhase.IDLE && activeTargetPackage.isNotEmpty() && currentForegroundPackage.isNotEmpty() && currentForegroundPackage != activeTargetPackage) {
            triggerKillSwitch("PACKAGE_CHANGED")
            return
        }

        val root = rootInActiveWindow
        if (isPaymentPage(root) || isModalBlockingDialog(root)) {
            if (isPaymentPage(root)) {
                isPaymentScreenDetected = true
                if (phase != ExecutionPhase.IDLE) {
                    triggerKillSwitch("PAYMENT_PAGE_DETECTED")
                }
            } else if (phase == ExecutionPhase.GOTCHA) {
                triggerKillSwitch("BLOCKING_MODAL_DETECTED")
            }
        }
    }

    override fun onInterrupt() {
        triggerKillSwitch("SERVICE_INTERRUPTED")
    }

    override fun onDestroy() {
        triggerKillSwitch("SERVICE_DESTROYED")
        serviceScope.cancel()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun triggerKillSwitch(reason: String = "KILL_SWITCH") {
        phase = ExecutionPhase.IDLE
        executionJob?.cancel()
        executionJob = null
        onStatusChanged?.invoke(ExecutionPhase.IDLE, reason)
    }

    fun startWarAndGotcha(
        plan: DispatchPlan,
        buttonBounds: Rect,
        enableGotchaMicroJitter: Boolean = true,
        staleUiTimeoutMs: Long = DEFAULT_STALE_UI_TIMEOUT_MS
    ) {
        if (plan.targetPackage !in allowedPackages) {
            triggerKillSwitch("INVALID_TARGET_PACKAGE")
            return
        }
        activeTargetPackage = plan.targetPackage
        isPaymentScreenDetected = false
        consecutiveFailedDispatches = 0
        lastUiEventElapsedMs = SystemClock.elapsedRealtime()
        phase = ExecutionPhase.WAR
        onStatusChanged?.invoke(ExecutionPhase.WAR, "ARMED -> ${plan.targetPackage}")

        executionJob?.cancel()
        executionJob = serviceScope.launch {
            val sessionStartMs = SystemClock.elapsedRealtime()

            while (isActive && SystemClock.elapsedRealtime() < plan.warTriggerMonotonicMs) {
                if (!isExecutionSafe(sessionStartMs, plan.maxDurationMs, staleUiTimeoutMs, checkUiStale = false)) {
                    return@launch
                }
                delay(1L)
            }

            if (!isExecutionSafe(sessionStartMs, plan.maxDurationMs, staleUiTimeoutMs, checkUiStale = false)) {
                return@launch
            }

            dispatchTap(plan.baseX, plan.baseY)
            lastUiEventElapsedMs = SystemClock.elapsedRealtime()

            phase = ExecutionPhase.GOTCHA
            onStatusChanged?.invoke(ExecutionPhase.GOTCHA, "GOTCHA! LOOP")
            var tapCount = 0

            while (isActive && isExecutionSafe(sessionStartMs, plan.maxDurationMs, staleUiTimeoutMs, checkUiStale = true)) {
                val activeRoot = rootInActiveWindow
                if (isPaymentPage(activeRoot)) {
                    isPaymentScreenDetected = true
                    triggerKillSwitch("PAYMENT_PAGE_DETECTED")
                    return@launch
                }
                if (isModalBlockingDialog(activeRoot)) {
                    triggerKillSwitch("BLOCKING_MODAL_DETECTED")
                    return@launch
                }

                val (tapX, tapY) = if (enableGotchaMicroJitter) {
                    clampedMicroJitter(plan.baseX, plan.baseY, buttonBounds, radiusPx = 3f)
                } else {
                    plan.baseX to plan.baseY
                }

                val accepted = dispatchTap(tapX, tapY)
                if (!accepted) {
                    consecutiveFailedDispatches++
                    if (consecutiveFailedDispatches >= DEFAULT_MAX_CONSECUTIVE_FAILED_GESTURES) {
                        triggerKillSwitch("GESTURE_BLOCKED_OR_UI_FROZEN")
                        return@launch
                    }
                } else {
                    consecutiveFailedDispatches = 0
                }
                tapCount++

                val stepDelay = Random.nextLong(plan.gotchaMinIntervalMs, plan.gotchaMaxIntervalMs + 1L)
                delay(stepDelay)

                if (tapCount % 8 == 0) {
                    delay(Random.nextLong(120L, 220L))
                }
            }
        }
    }

    private fun isExecutionSafe(
        sessionStartMs: Long,
        maxDurationMs: Long,
        staleUiTimeoutMs: Long,
        checkUiStale: Boolean
    ): Boolean {
        if (phase == ExecutionPhase.IDLE) return false
        if (isPaymentScreenDetected) {
            triggerKillSwitch("PAYMENT_PAGE_DETECTED")
            return false
        }
        if (currentForegroundPackage.isNotEmpty() && currentForegroundPackage != activeTargetPackage) {
            triggerKillSwitch("PACKAGE_CHANGED")
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if ((now - sessionStartMs) >= maxDurationMs) {
            triggerKillSwitch("MAX_DURATION_10_MIN")
            return false
        }
        if (checkUiStale && (now - lastUiEventElapsedMs) >= staleUiTimeoutMs) {
            triggerKillSwitch("UI_FROZEN_STALE_SCREEN")
            return false
        }
        return true
    }

    private fun clampedMicroJitter(
        baseX: Float,
        baseY: Float,
        bounds: Rect,
        radiusPx: Float
    ): Pair<Float, Float> {
        val dx = Random.nextFloat() * (radiusPx * 2f) - radiusPx
        val dy = Random.nextFloat() * (radiusPx * 2f) - radiusPx
        val minX = (bounds.left + 4).toFloat()
        val maxX = (bounds.right - 4).toFloat().coerceAtLeast(minX)
        val minY = (bounds.top + 4).toFloat()
        val maxY = (bounds.bottom - 4).toFloat().coerceAtLeast(minY)
        return (baseX + dx).coerceIn(minX, maxX) to (baseY + dy).coerceIn(minY, maxY)
    }

    private fun dispatchTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 18L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun isPaymentPage(root: AccessibilityNodeInfo?): Boolean {
        root ?: return false
        val paymentKeywords = listOf(
            "metode pembayaran",
            "pilih pembayaran",
            "rincian pembayaran",
            "total pembayaran",
            "bayar dalam",
            "virtual account",
            "shopeepay",
            "gopay",
            "bca virtual",
            "mandiri virtual",
            "bri virtual",
            "kode pembayaran"
        )
        val paymentViewIds = listOf(
            "payment",
            "checkout_payment",
            "pay_method",
            "btn_pay"
        )
        return matchesNodeSignal(root, paymentKeywords, paymentViewIds)
    }

    private fun isModalBlockingDialog(root: AccessibilityNodeInfo?): Boolean {
        root ?: return false
        val modalKeywords = listOf(
            "stok habis",
            "produk habis",
            "tidak tersedia",
            "terjadi kesalahan",
            "coba lagi nanti",
            "verifikasi keamanan",
            "captcha"
        )
        return matchesNodeSignal(root, modalKeywords, emptyList())
    }

    private fun matchesNodeSignal(
        node: AccessibilityNodeInfo,
        keywords: List<String>,
        viewIdTokens: List<String>
    ): Boolean {
        val text = node.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
        val viewId = node.viewIdResourceName?.lowercase(Locale.ROOT).orEmpty()

        if (text.isNotEmpty() && keywords.any { text.contains(it) }) return true
        if (desc.isNotEmpty() && keywords.any { desc.contains(it) }) return true
        if (viewId.isNotEmpty() && viewIdTokens.any { viewId.contains(it) }) return true

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = matchesNodeSignal(child, keywords, viewIdTokens)
            child.recycle()
            if (hit) return true
        }
        return false
    }
}
