package com.timesync.autoclicker

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.timesync.autoclicker.databinding.ActivityMainBinding
import com.timesync.autoclicker.model.RunMode
import com.timesync.autoclicker.model.TargetApp
import com.timesync.autoclicker.model.TimesyncConfig
import com.timesync.autoclicker.service.OverlayHudService
import com.timesync.autoclicker.service.TimesyncAccessibilityService
import com.timesync.autoclicker.util.PrefsManager
import com.timesync.autoclicker.util.TimeSyncManager
import com.timesync.autoclicker.util.TimesyncConfigValidator
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefsManager: PrefsManager
    private val uiHandler = Handler(Looper.getMainLooper())

    private val clockUpdater = object : Runnable {
        override fun run() {
            binding.tvLiveClock.text = TimeSyncManager.formatWib()
            uiHandler.postDelayed(this, 33L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefsManager = PrefsManager(this)
        val saved = prefsManager.loadConfig()
        TimeSyncManager.initializeWithOffset(saved.clockOffsetMs)

        populateUiFromConfig(saved)
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(clockUpdater)
        refreshCoordinateLabel()
        refreshServiceStatus()
        updateOffsetBadges(TimeSyncManager.lockedOffsetMs)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(clockUpdater)
        super.onPause()
    }

    private fun populateUiFromConfig(config: TimesyncConfig) {
        when (config.targetApp) {
            TargetApp.SHOPEE_LITE -> binding.chipShopeeLite.isChecked = true
            TargetApp.SHOPEE -> binding.chipShopee.isChecked = true
            TargetApp.TOKOPEDIA -> binding.chipTokopedia.isChecked = true
        }

        if (config.runMode == RunMode.GOTCHA) {
            binding.chipModeGotcha.isChecked = true
        } else {
            binding.chipModeWar.isChecked = true
        }

        binding.cbShopeePuzzle.isChecked = config.puzzleEnabled
        binding.cbAutoStopPayment.isChecked = true
        binding.cbAutoStopPayment.isEnabled = false
        binding.etTargetTime.setText(config.targetTimeText)
        binding.etT1Correction.setText(config.t1CorrectionMs.toString())
        binding.etT1ToT2Delay.setText(config.t1ToT2DelayMs.toString())
        binding.etRepeatInterval.setText(config.repeatIntervalMs.toString())
        binding.etGotchaMinutes.setText(config.gotchaMaxMinutes.toString())

        updateOffsetBadges(config.clockOffsetMs)
        updateModeHints()
    }

    private fun setupListeners() {
        binding.btnSyncTime.setOnClickListener {
            binding.btnSyncTime.isEnabled = false
            binding.btnSyncTime.text = "Syncing NTP..."
            lifecycleScope.launch {
                try {
                    val res = TimeSyncManager.syncWithBmkgNtp()
                    res.onSuccess { offset ->
                        updateOffsetBadges(offset)
                        prefsManager.saveConfig(collectConfigFromUi().copy(clockOffsetMs = offset))
                        Toast.makeText(
                            this@MainActivity,
                            "Waktu tersinkron dari NTP BMKG. Offset: ${formatOffset(offset)}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }.onFailure { err ->
                        binding.tvSyncBadge.text = "SYNC GAGAL • NTP BMKG"
                        binding.tvOffsetDetail.text = err.message ?: "Server NTP BMKG tidak dapat dijangkau."
                        Toast.makeText(this@MainActivity, "Gagal sinkronisasi: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                } catch (error: Exception) {
                    binding.tvSyncBadge.text = "SYNC GAGAL • NTP BMKG"
                    binding.tvOffsetDetail.text = error.message ?: error.javaClass.simpleName
                    Toast.makeText(this@MainActivity, "Sinkronisasi gagal: ${error.message}", Toast.LENGTH_LONG).show()
                } finally {
                    binding.btnSyncTime.isEnabled = true
                    binding.btnSyncTime.text = "Sync NTP BMKG"
                }
            }
        }

        binding.chipGroupApp.setOnCheckedStateChangeListener { _, _ ->
            if (binding.chipShopeeLite.isChecked) {
                binding.etRepeatInterval.setText("180")
            }
            updateModeHints()
        }

        binding.chipGroupMode.setOnCheckedStateChangeListener { _, _ ->
            updateModeHints()
        }

        binding.btnPreset00.setOnClickListener { binding.etTargetTime.setText("00:00:00:000") }
        binding.btnPreset12.setOnClickListener { binding.etTargetTime.setText("12:00:00:000") }
        binding.btnPreset18.setOnClickListener { binding.etTargetTime.setText("18:00:00:000") }
        binding.btnPreset20.setOnClickListener { binding.etTargetTime.setText("20:00:00:000") }

        binding.btnPermOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnPermAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnAppInfoRestricted.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnLaunchHud.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Izinkan Overlay terlebih dahulu!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val rawValidation = validateRawInputFields()
            if (rawValidation != null) {
                Toast.makeText(this, rawValidation, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val config = collectConfigFromUi()
            val validationError = TimesyncConfigValidator.validate(config)
            if (validationError != null) {
                Toast.makeText(this, validationError, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (packageManager.getLaunchIntentForPackage(config.targetApp.packageName) == null) {
                Toast.makeText(this, "Aplikasi target belum terpasang.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            prefsManager.saveConfig(config)
            refreshCoordinateLabel()

            try {
                startForegroundService(Intent(this, OverlayHudService::class.java))
                Toast.makeText(this, "Floating HUD & Marker T1/T2 aktif", Toast.LENGTH_SHORT).show()
            } catch (error: Exception) {
                Toast.makeText(
                    this,
                    "HUD gagal dijalankan: ${error.message ?: error.javaClass.simpleName}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        binding.btnEmergencyStopMain.setOnClickListener {
            TimesyncAccessibilityService.instance?.stopAutomation("STOP DARI MAIN UI")
            stopService(Intent(this, OverlayHudService::class.java))
            Toast.makeText(this, "Semua otomatisasi dihentikan & overlay ditutup", Toast.LENGTH_SHORT).show()
        }
    }

    private fun validateRawInputFields(): String? {
        if (binding.etTargetTime.text?.toString()?.trim().isNullOrEmpty()) {
            return "Jam target wajib diisi."
        }
        if (binding.etT1Correction.text?.toString()?.toLongOrNull() == null) {
            return "Koreksi T1 harus berupa angka milidetik."
        }
        val delay = binding.etT1ToT2Delay.text?.toString()?.toLongOrNull()
            ?: return "Jeda T1 ke T2 harus berupa angka."
        if (delay !in 30L..900L) return "Jeda T1 ke T2 harus 30–900 ms."
        val interval = binding.etRepeatInterval.text?.toString()?.toLongOrNull()
            ?: return "Interval WAR harus berupa angka."
        if (interval !in 80L..2_000L) return "Interval WAR harus 80–2.000 ms."
        val gotcha = binding.etGotchaMinutes.text?.toString()?.toIntOrNull()
            ?: return "Durasi GOTCHA harus berupa angka."
        if (gotcha !in 1..60) return "Durasi GOTCHA harus 1–60 menit."
        return null
    }

    private fun refreshServiceStatus() {
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val component = ComponentName(this, TimesyncAccessibilityService::class.java).flattenToString()
        val enabled = enabledServices.split(':').any { it.equals(component, ignoreCase = true) }
        binding.tvServiceStatus.text = if (enabled && TimesyncAccessibilityService.instance != null) {
            "ACCESSIBILITY AKTIF • ENGINE TERHUBUNG"
        } else if (enabled) {
            "ACCESSIBILITY AKTIF DI SETELAN • MENUNGGU KONEKSI ENGINE"
        } else {
            "ACCESSIBILITY BELUM AKTIF • START AKAN DITOLAK"
        }
    }

    private fun collectConfigFromUi(): TimesyncConfig {
        val current = prefsManager.loadConfig()
        val app = when {
            binding.chipShopee.isChecked -> TargetApp.SHOPEE
            binding.chipTokopedia.isChecked -> TargetApp.TOKOPEDIA
            else -> TargetApp.SHOPEE_LITE
        }
        val mode = if (binding.chipModeGotcha.isChecked) RunMode.GOTCHA else RunMode.WAR

        return current.copy(
            targetApp = app,
            runMode = mode,
            targetTimeText = binding.etTargetTime.text?.toString()?.trim().orEmpty().ifEmpty { "12:00:00:000" },
            clockOffsetMs = TimeSyncManager.lockedOffsetMs,
            t1CorrectionMs = binding.etT1Correction.text?.toString()?.toLongOrNull() ?: -35L,
            t1ToT2DelayMs = binding.etT1ToT2Delay.text?.toString()?.toLongOrNull() ?: 120L,
            repeatIntervalMs = binding.etRepeatInterval.text?.toString()?.toLongOrNull() ?: 180L,
            gotchaMaxMinutes = binding.etGotchaMinutes.text?.toString()?.toIntOrNull()?.coerceIn(1, 60) ?: 10,
            puzzleEnabled = binding.cbShopeePuzzle.isChecked,
            autoStopOnPayment = true
        )
    }

    private fun updateModeHints() {
        binding.tvAppModeHint.text = when {
            binding.chipShopeeLite.isChecked ->
                "Shopee Lite aktif: mode 1 target utama (T1 ORDER) dengan interval default 180 ms."
            binding.chipShopee.isChecked ->
                "Shopee aktif: mode multi-target (T1 → T2) dengan jeda terkalibrasi."
            else ->
                "Tokopedia aktif: mode multi-target (T1 → T2) dengan jeda terkalibrasi."
        }

        binding.tvRunModeInfo.text = if (binding.chipModeGotcha.isChecked) {
            "Setelah rangkaian WAR selesai, Gotcha berjalan dengan ritme 180–320 ms dan Auto-Stop sesuai batas menit."
        } else {
            "Mode WAR: Tembak tepat di jam target WIB dengan koreksi presisi."
        }
    }

    private fun updateOffsetBadges(offsetMs: Long) {
        if (!TimeSyncManager.isSyncReady) {
            binding.tvSyncBadge.text = "BELUM SINKRON • NTP BMKG"
            binding.tvOffsetDetail.text = "Tekan Sync NTP BMKG sebelum ARM. Pembanding manual: time.is/id/Indonesia."
            return
        }
        val formatted = formatOffset(offsetMs)
        binding.tvSyncBadge.text = "BMKG NTP • WIB • OFFSET $formatted"
        binding.tvOffsetDetail.text =
            "NTP RTT terbaik: ${TimeSyncManager.lastRoundTripMs} ms • Jadwal memakai monotonic clock. Pembanding: time.is/id/Indonesia."
    }

    private fun formatOffset(offsetMs: Long): String =
        if (offsetMs >= 0) "+${offsetMs} ms" else "${offsetMs} ms"

    private fun refreshCoordinateLabel() {
        val cfg = prefsManager.loadConfig()
        binding.tvCoordinatesStatus.text =
            "Koordinat T1: (${cfg.t1X}, ${cfg.t1Y}) • T2: (${cfg.t2X}, ${cfg.t2Y})"
    }
}
