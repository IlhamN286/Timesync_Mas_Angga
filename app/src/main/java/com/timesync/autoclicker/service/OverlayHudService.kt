package com.timesync.autoclicker.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import android.text.InputType
import android.app.AlertDialog
import androidx.core.app.NotificationCompat
import com.timesync.autoclicker.R
import com.timesync.autoclicker.model.RunMode
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import com.timesync.autoclicker.util.TimesyncConfigValidator

class OverlayHudService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefsManager: PrefsManager
    private var hudView: View? = null
    private var markerT1View: View? = null
    private var markerT2View: View? = null
    private var miniButtonView: Button? = null
    private lateinit var miniButtonParams: WindowManager.LayoutParams

    private lateinit var hudParams: WindowManager.LayoutParams
    private lateinit var t1Params: WindowManager.LayoutParams
    private lateinit var t2Params: WindowManager.LayoutParams

    private val handler = Handler(Looper.getMainLooper())
    private val clockTicker = object : Runnable {
        override fun run() {
            hudView?.findViewById<TextView>(R.id.tvHudClock)?.text = TimeSyncManager.formatWib()
            hudView?.findViewById<TextView>(R.id.tvHudStatus)?.text =
                TimesyncAccessibilityService.currentStatusText
            val running = TimesyncAccessibilityService.isRunning
            hudView?.findViewById<Button>(R.id.btnHudStartStop)?.text =
                if (running) "STOP" else "START"
            // Match the reference behavior: once WAR starts, hide the target-time
            // editor so the HUD only shows the live clock and STOP control.
            hudView?.findViewById<Button>(R.id.btnHudTimeAdjust)?.visibility =
                if (running) View.GONE else View.VISIBLE
            hudView?.findViewById<android.widget.Switch>(R.id.switchHudGotcha)?.isEnabled =
                !running
            handler.postDelayed(this, 100L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        START_NOT_STICKY

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefsManager = PrefsManager(this)
        startForegroundNotification()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        try {
            setupOverlays()
            handler.post(clockTicker)
        } catch (_: SecurityException) {
            removeOverlays()
            stopSelf()
        } catch (_: WindowManager.BadTokenException) {
            removeOverlays()
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(clockTicker)
        // Hiding uses GONE and keeps this service alive. If the service is actually
        // destroyed, stop automation so no invisible WAR/GOTCHA can continue.
        if (TimesyncAccessibilityService.isRunning) {
            TimesyncAccessibilityService.instance?.stopAutomation("HUD DITUTUP • OTOMASI DIHENTIKAN")
        }
        removeOverlays()
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val channelId = "timesync_hud_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            "Timesync Floating HUD",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_timesync_logo)
            .setContentTitle("Timesync HUD Aktif")
            .setContentText("Siap untuk Mode WAR, Gotcha!, & Puzzle Shopee")
            .setOngoing(true)
            .build()

        startForeground(1001, notification)
    }

    private fun setupOverlays() {
        val config = prefsManager.loadConfig()
        val overlayType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        // 1. Floating HUD Pill
        hudView = LayoutInflater.from(this).inflate(R.layout.overlay_hud, null)
        hudParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 140
        }

        val dragHandle = hudView!!.findViewById<View>(R.id.hudDragHandle)
        attachDragListener(dragHandle, hudView!!, hudParams, onTap = { showTargetTimeEditor() }) {}

        hudView!!.findViewById<Button>(R.id.btnHudTimeAdjust).setOnClickListener {
            showTargetTimeEditor()
        }

        val gotchaSwitch = hudView!!.findViewById<android.widget.Switch>(R.id.switchHudGotcha)
        gotchaSwitch.isChecked = config.runMode == RunMode.GOTCHA
        gotchaSwitch.setOnCheckedChangeListener { _, checked ->
            val latest = prefsManager.loadConfig()
            prefsManager.saveConfig(latest.copy(runMode = if (checked) RunMode.GOTCHA else RunMode.WAR))
        }

        hudView!!.findViewById<Button>(R.id.btnHudStartStop).setOnClickListener {
            val engine = TimesyncAccessibilityService.instance
            if (TimesyncAccessibilityService.isRunning) {
                engine?.stopAutomation("STOP MANUAL (KILL-SWITCH)")
                hudView?.findViewById<Button>(R.id.btnHudStartStop)?.text = "START"
                return@setOnClickListener
            }
            if (engine == null) {
                TimesyncAccessibilityService.publishExternalStatus(
                    "START DITOLAK • ACCESSIBILITY SERVICE BELUM TERHUBUNG"
                )
                Toast.makeText(
                    this,
                    "Aktifkan Accessibility Service Timesync terlebih dahulu!",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            val latestConfig = prefsManager.loadConfig()
            if (!TimeSyncManager.isSyncReady) {
                val message = "START DITOLAK • SINKRONISASI NTP BELUM BERHASIL"
                TimesyncAccessibilityService.publishExternalStatus(message)
                Toast.makeText(this, "Sinkronkan waktu WIB terlebih dahulu dari aplikasi utama.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (packageManager.getLaunchIntentForPackage(latestConfig.targetApp.packageName) == null) {
                TimesyncAccessibilityService.publishExternalStatus("START DITOLAK • APLIKASI TARGET TIDAK TERPASANG")
                Toast.makeText(this, "Aplikasi target belum terpasang.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (latestConfig.runMode == RunMode.GOTCHA && latestConfig.targetApp.name != "SHOPEE") {
                TimesyncAccessibilityService.publishExternalStatus("START DITOLAK • GOTCHA HANYA UNTUK SHOPEE")
                Toast.makeText(this, "Gotcha setelah WAR saat ini hanya didukung untuk alur Shopee T1/T2.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val startGotchaAfterWar = latestConfig.runMode == RunMode.GOTCHA
            val validationError = TimesyncConfigValidator.validate(
                latestConfig.copy(runMode = RunMode.WAR),
                startGotchaAfterWar
            )
            if (validationError != null) {
                TimesyncAccessibilityService.publishExternalStatus("START DITOLAK • $validationError")
                Toast.makeText(this, validationError, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val started = engine.startWarSession(
                latestConfig.copy(runMode = RunMode.WAR),
                startGotchaAfterWar = startGotchaAfterWar
            )
            if (!started) {
                Toast.makeText(
                    this,
                    TimesyncAccessibilityService.currentStatusText,
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        hudView!!.findViewById<Button>(R.id.btnHudClose).setOnClickListener {
            TimesyncAccessibilityService.instance?.stopAutomation("HUD DITUTUP • OTOMASI DIHENTIKAN")
            stopSelf()
        }

        hudView!!.findViewById<Button>(R.id.btnHudHide).setOnClickListener {
            hideHudAndMarkers()
        }

        windowManager.addView(hudView, hudParams)

        // Mini launcher: keeps the service alive while the full HUD and target markers are hidden.
        miniButtonView = Button(this).apply {
            text = "TS"
            textSize = 11f
            setTextColor(android.graphics.Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.rgb(32, 116, 190))
            setOnClickListener { showHudAndMarkers() }
        }
        miniButtonParams = WindowManager.LayoutParams(
            dpToPx(44),
            dpToPx(44),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 12
            y = 220
        }
        windowManager.addView(miniButtonView, miniButtonParams)
        miniButtonView?.visibility = View.GONE

        // 2. Marker T1 (Selalu tampil)
        markerT1View = LayoutInflater.from(this).inflate(R.layout.overlay_marker, null).apply {
            findViewById<TextView>(R.id.tvMarkerLabel).text =
                if (config.targetApp.singleTargetDefault) "T1*" else "T1"
        }
        t1Params = WindowManager.LayoutParams(
            dpToPx(46),
            dpToPx(46),
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (config.t1X - dpToPx(23)).coerceIn(0, (resources.displayMetrics.widthPixels - dpToPx(46)).coerceAtLeast(0))
            y = (config.t1Y - dpToPx(23)).coerceIn(0, (resources.displayMetrics.heightPixels - dpToPx(46)).coerceAtLeast(0))
        }
        attachDragListener(markerT1View!!, markerT1View!!, t1Params) {
            saveCurrentMarkerCoordinates()
        }
        windowManager.addView(markerT1View, t1Params)

        // 3. Marker T2 (Tampil untuk mode multi-target Shopee / Tokopedia)
        if (!config.targetApp.singleTargetDefault) {
            markerT2View = LayoutInflater.from(this).inflate(R.layout.overlay_marker, null).apply {
                setBackgroundResource(R.drawable.bg_marker_t2)
                findViewById<TextView>(R.id.tvMarkerLabel).text = "T2"
            }
            t2Params = WindowManager.LayoutParams(
                dpToPx(46),
                dpToPx(46),
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = config.t2X - dpToPx(23)
                y = config.t2Y - dpToPx(23)
            }
            attachDragListener(markerT2View!!, markerT2View!!, t2Params) {
                saveCurrentMarkerCoordinates()
            }
            windowManager.addView(markerT2View, t2Params)
        }
    }

    private fun showTargetTimeEditor() {
        if (TimesyncAccessibilityService.isRunning) {
            Toast.makeText(this, "STOP otomasi sebelum mengubah jam target.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val current = prefsManager.loadConfig()
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_TEXT
                hint = "HH:mm:ss:SSS"
                setSingleLine(true)
                setText(current.targetTimeText)
                setSelection(text.length)
                textSize = 20f
                isFocusableInTouchMode = true
            }
            // Use the platform dialog: this Service is themed with Material3, not
            // an AppCompatActivity. AppCompat AlertDialog here can crash on some devices.
            val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Atur Jam Target WAR (WIB)")
                .setMessage("Ubah jam target langsung dari Floating HUD. Format: HH:mm:ss:SSS")
                .setView(input)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Simpan", null)
                .create()

            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            dialog.setOnShowListener {
                dialog.window?.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                )
                input.requestFocus()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val value = input.text?.toString()?.trim().orEmpty()
                    val parts = value.split(":").mapNotNull { it.toIntOrNull() }
                    val valid = value.matches(Regex("\\d{2}:\\d{2}:\\d{2}:\\d{3}")) &&
                        parts.size == 4 && parts[0] in 0..23 && parts[1] in 0..59 &&
                        parts[2] in 0..59 && parts[3] in 0..999
                    if (!valid) {
                        input.error = "Gunakan format HH:mm:ss:SSS"
                        return@setOnClickListener
                    }
                    prefsManager.saveConfig(current.copy(targetTimeText = value))
                    Toast.makeText(this, "Jam target diperbarui: $value", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            dialog.show()
        } catch (error: Exception) {
            Toast.makeText(
                this,
                "Editor jam gagal dibuka: ${error.message ?: error.javaClass.simpleName}",
                Toast.LENGTH_LONG
            ).show()
            currentStatusForNotification("EDITOR JAM GAGAL • ${error.javaClass.simpleName}")
        }
    }

    private fun hideHudAndMarkers() {
        hudView?.visibility = View.GONE
        markerT1View?.visibility = View.GONE
        markerT2View?.visibility = View.GONE
        miniButtonView?.visibility = View.VISIBLE
        currentStatusForNotification("HUD DISEMBUNYIKAN • OTOMATISASI TETAP BERJALAN")
    }

    private fun showHudAndMarkers() {
        miniButtonView?.visibility = View.GONE
        hudView?.visibility = View.VISIBLE
        markerT1View?.visibility = View.VISIBLE
        markerT2View?.visibility = View.VISIBLE
    }

    private fun currentStatusForNotification(message: String) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, "timesync_hud_channel")
            .setSmallIcon(R.drawable.ic_timesync_logo)
            .setContentTitle("Timesync tetap aktif")
            .setContentText(message)
            .setOngoing(true)
            .build()
        notificationManager.notify(1001, notification)
    }

    private fun saveCurrentMarkerCoordinates() {
        val half = dpToPx(23)
        val t1CenterX = t1Params.x + half
        val t1CenterY = t1Params.y + half
        val current = prefsManager.loadConfig()
        val t2CenterX = if (::t2Params.isInitialized) t2Params.x + half else current.t2X
        val t2CenterY = if (::t2Params.isInitialized) t2Params.y + half else current.t2Y
        prefsManager.updateCoordinates(t1CenterX, t1CenterY, t2CenterX, t2CenterY)
    }

    private fun attachDragListener(
        touchTarget: View,
        rootToMove: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)? = null,
        onDrop: () -> Unit
    ) {
        touchTarget.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var moved = false
            private val touchSlop = ViewConfiguration.get(this@OverlayHudService).scaledTouchSlop

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - initialTouchX
                        val deltaY = event.rawY - initialTouchY
                        if (!moved && (kotlin.math.abs(deltaX) > touchSlop || kotlin.math.abs(deltaY) > touchSlop)) {
                            moved = true
                        }
                        if (!moved) return true
                        val maxX = (resources.displayMetrics.widthPixels - rootToMove.width).coerceAtLeast(0)
                        val maxY = (resources.displayMetrics.heightPixels - rootToMove.height).coerceAtLeast(0)
                        params.x = (initialX + deltaX.toInt()).coerceIn(0, maxX)
                        params.y = (initialY + deltaY.toInt()).coerceIn(0, maxY)
                        runCatching { windowManager.updateViewLayout(rootToMove, params) }.onFailure { stopSelf() }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) onDrop() else onTap?.invoke()
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun removeOverlays() {
        hudView?.let { runCatching { windowManager.removeView(it) } }
        markerT1View?.let { runCatching { windowManager.removeView(it) } }
        markerT2View?.let { runCatching { windowManager.removeView(it) } }
        miniButtonView?.let { runCatching { windowManager.removeView(it) } }
        hudView = null
        markerT1View = null
        markerT2View = null
        miniButtonView = null
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()
}
