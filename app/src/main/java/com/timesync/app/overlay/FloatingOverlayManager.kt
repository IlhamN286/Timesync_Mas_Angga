package com.timesync.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.timesync.app.data.PresetConfig
import com.timesync.app.data.PresetRepository
import com.timesync.app.time.MonotonicTimeSync
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class FloatingOverlayManager(
    private val context: Context,
    private val timeSync: MonotonicTimeSync,
    private val presetRepo: PresetRepository,
    private val onStartWarClicked: (PresetConfig) -> Unit,
    private val onStopKillSwitchClicked: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hudContainer: LinearLayout? = null
    private var hudStatusText: TextView? = null
    private var hudClockText: TextView? = null
    private var markerT1View: TextView? = null
    private var markerT2View: TextView? = null

    private var currentConfig: PresetConfig = presetRepo.load(presetRepo.getSelectedPreset())
    private var isShowing = false
    private var lastDisplayedClockStr = ""

    private val wibFormatter = SimpleDateFormat("HH:mm:ss.SSS 'WIB'", Locale.ENGLISH).apply {
        timeZone = TimeZone.getTimeZone("Asia/Jakarta")
    }

    private val clockTicker = object : Runnable {
        override fun run() {
            if (!isShowing) return
            val wibNow = timeSync.currentWibEpochMs()
            val snap = timeSync.snapshot()
            val syncBadge = when {
                snap.isLocked && snap.isHealthy -> "LOCKED ${snap.clockOffsetMs}ms (±${snap.postLockToleranceMs}ms)"
                snap.isHealthy -> "SYNC OK ${snap.clockOffsetMs}ms"
                else -> "SYNCING"
            }
            val nextText = "${wibFormatter.format(Date(wibNow))}  |  $syncBadge"
            if (nextText != lastDisplayedClockStr) {
                lastDisplayedClockStr = nextText
                hudClockText?.text = nextText
            }
            mainHandler.postDelayed(this, 50L)
        }
    }

    fun show(config: PresetConfig) {
        currentConfig = config
        if (isShowing) {
            updateConfig(config)
            return
        }
        isShowing = true
        createHudWithClockBelow()
        createTargetMarkers()
        mainHandler.post(clockTicker)
    }

    fun updateConfig(config: PresetConfig) {
        currentConfig = config
        hudStatusText?.text = "TIMESYNC • ${config.preset.label} (Corr ${config.t1CorrectionMs}ms)"
        markerT1View?.let { moveMarker(it, config.t1X, config.t1Y) }
        markerT2View?.let { moveMarker(it, config.t2X, config.t2Y) }
    }

    fun updateHudStatus(status: String) {
        mainHandler.post {
            hudStatusText?.text = status
        }
    }

    fun hide() {
        isShowing = false
        mainHandler.removeCallbacks(clockTicker)
        listOf(hudContainer, markerT1View, markerT2View).forEach { view ->
            if (view != null) {
                runCatching { windowManager.removeView(view) }
            }
        }
        hudContainer = null
        markerT1View = null
        markerT2View = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createHudWithClockBelow() {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 18, 24, 18)
            elevation = 24f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB12161F"))
                cornerRadius = 24f
                setStroke(2, Color.parseColor("#38BDF8"))
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val statusTv = TextView(context).apply {
            text = "TIMESYNC • ${currentConfig.preset.label}"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 16, 0)
        }

        val btnStart = Button(context).apply {
            text = "ARM"
            textSize = 11f
            minWidth = 110
            setOnClickListener { onStartWarClicked(currentConfig) }
        }

        val btnStop = Button(context).apply {
            text = "STOP"
            textSize = 12f
            minWidth = 128
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#DC2626"))
            setOnClickListener { onStopKillSwitchClicked() }
        }

        topRow.addView(statusTv)
        topRow.addView(btnStart)
        topRow.addView(btnStop)

        val clockTv = TextView(context).apply {
            text = "00:00:00.000 WIB  |  time.is/id/Jakarta"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setPadding(0, 8, 0, 0)
        }

        root.addView(topRow)
        root.addView(clockTv)

        val (safeX, safeY) = clampToSafeScreenZone(40, 140, reserveWidth = 520, reserveHeight = 160)
        val params = buildOverlayLayoutParams(x = safeX, y = safeY)
        attachDragListener(root, params, reserveWidth = 520, reserveHeight = 160)

        windowManager.addView(root, params)
        hudContainer = root
        hudStatusText = statusTv
        hudClockText = clockTv
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createTargetMarkers() {
        val t1 = buildMarkerBadge("T1", "#EF4444")
        val t2 = buildMarkerBadge("T2", "#10B981")

        val (x1, y1) = clampToSafeScreenZone(
            currentConfig.t1X.toInt() - 36,
            currentConfig.t1Y.toInt() - 36,
            reserveWidth = 72,
            reserveHeight = 72
        )
        val (x2, y2) = clampToSafeScreenZone(
            currentConfig.t2X.toInt() - 36,
            currentConfig.t2Y.toInt() - 36,
            reserveWidth = 72,
            reserveHeight = 72
        )

        val p1 = buildOverlayLayoutParams(x1, y1)
        val p2 = buildOverlayLayoutParams(x2, y2)

        attachMarkerDrag(t1, p1, isT1 = true)
        attachMarkerDrag(t2, p2, isT1 = false)

        windowManager.addView(t1, p1)
        windowManager.addView(t2, p2)

        markerT1View = t1
        markerT2View = t2
    }

    private fun buildMarkerBadge(label: String, hexColor: String): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            width = 72
            height = 72
            elevation = 26f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(hexColor))
                setStroke(3, Color.WHITE)
            }
        }

    private fun moveMarker(view: View, centerX: Float, centerY: Float) {
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        val (sx, sy) = clampToSafeScreenZone(
            (centerX - 36f).toInt(),
            (centerY - 36f).toInt(),
            reserveWidth = 72,
            reserveHeight = 72
        )
        lp.x = sx
        lp.y = sy
        runCatching { windowManager.updateViewLayout(view, lp) }
    }

    private fun clampToSafeScreenZone(
        rawX: Int,
        rawY: Int,
        reserveWidth: Int,
        reserveHeight: Int
    ): Pair<Int, Int> {
        val dm = context.resources.displayMetrics
        val marginEdge = 16
        val topStatusInset = 48
        val bottomNavInset = 84

        val maxX = (dm.widthPixels - reserveWidth - marginEdge).coerceAtLeast(marginEdge)
        val maxY = (dm.heightPixels - reserveHeight - bottomNavInset).coerceAtLeast(topStatusInset)

        return rawX.coerceIn(marginEdge, maxX) to rawY.coerceIn(topStatusInset, maxY)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        target: View,
        params: WindowManager.LayoutParams,
        reserveWidth: Int,
        reserveHeight: Int
    ) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (nx, ny) = clampToSafeScreenZone(
                        initX + (event.rawX - touchX).toInt(),
                        initY + (event.rawY - touchY).toInt(),
                        reserveWidth = target.width.takeIf { it > 0 } ?: reserveWidth,
                        reserveHeight = target.height.takeIf { it > 0 } ?: reserveHeight
                    )
                    params.x = nx
                    params.y = ny
                    windowManager.updateViewLayout(target, params)
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachMarkerDrag(marker: View, params: WindowManager.LayoutParams, isT1: Boolean) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        marker.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (nx, ny) = clampToSafeScreenZone(
                        initX + (event.rawX - touchX).toInt(),
                        initY + (event.rawY - touchY).toInt(),
                        reserveWidth = 72,
                        reserveHeight = 72
                    )
                    params.x = nx
                    params.y = ny
                    windowManager.updateViewLayout(marker, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val centerX = params.x + 36f
                    val centerY = params.y + 36f
                    currentConfig = if (isT1) {
                        currentConfig.copy(t1X = centerX, t1Y = centerY)
                    } else {
                        currentConfig.copy(t2X = centerX, t2Y = centerY)
                    }
                    presetRepo.save(currentConfig)
                    true
                }
                else -> false
            }
        }
    }

    private fun buildOverlayLayoutParams(x: Int, y: Int): WindowManager.LayoutParams {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }
}
