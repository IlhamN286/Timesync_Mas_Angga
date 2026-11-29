package com.timesync.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.timesync.app.data.PresetConfig
import com.timesync.app.data.PresetRepository
import com.timesync.app.data.TargetAppPreset
import com.timesync.app.overlay.FloatingOverlayManager
import com.timesync.app.service.TimesyncAccessibilityService
import com.timesync.app.time.MonotonicTimeSync
import com.timesync.app.time.PreWarmer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var presetRepo: PresetRepository
    private val timeSync = MonotonicTimeSync("https://time.is/id/Jakarta")
    private lateinit var preWarmer: PreWarmer
    private lateinit var overlayManager: FloatingOverlayManager

    private lateinit var tvSyncInfo: TextView
    private lateinit var radioGroupPreset: RadioGroup
    private lateinit var etHour: EditText
    private lateinit var etMinute: EditText
    private lateinit var etSecond: EditText
    private lateinit var etCorrectionMs: EditText
    private lateinit var switchMicroJitter: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        presetRepo = PresetRepository(this)
        preWarmer = PreWarmer(timeSync, lifecycleScope)

        overlayManager = FloatingOverlayManager(
            context = this,
            timeSync = timeSync,
            presetRepo = presetRepo,
            onStartWarClicked = { config -> armPreWarmerAndService(config) },
            onStopKillSwitchClicked = {
                preWarmer.stop()
                TimesyncAccessibilityService.instance?.triggerKillSwitch("MANUAL_KILL_SWITCH")
                overlayManager.updateHudStatus("STOPPED (KILL-SWITCH)")
            }
        )

        setupUi()
        loadPresetToForm(presetRepo.getSelectedPreset())
        performInitialTimeIsSync(forceRelock = true)
    }

    private fun setupUi() {
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 48)
        }

        val title = TextView(this).apply {
            text = "Timesync — Flash Sale & Restock Controller"
            textSize = 18f
        }

        tvSyncInfo = TextView(this).apply {
            text = "Sumber Waktu: https://time.is/id/Jakarta (Menunggu sinkronisasi...)"
            setPadding(0, 16, 0, 24)
        }

        val btnSyncNow = Button(this).apply {
            text = "Uji & Kunci Waktu (time.is/id/Jakarta)"
            setOnClickListener { performInitialTimeIsSync(forceRelock = true) }
        }

        radioGroupPreset = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            TargetAppPreset.entries.forEach { preset ->
                addView(RadioButton(this@MainActivity).apply {
                    id = preset.ordinal + 100
                    text = "${preset.label} (${preset.packageName})"
                    tag = preset
                })
            }
            setOnCheckedChangeListener { group, checkedId ->
                val rb = group.findViewById<RadioButton>(checkedId)
                val selected = rb?.tag as? TargetAppPreset ?: return@setOnCheckedChangeListener
                presetRepo.setSelectedPreset(selected)
                loadPresetToForm(selected)
            }
        }

        etHour = EditText(this).apply { hint = "Jam Target WIB (0-23)" }
        etMinute = EditText(this).apply { hint = "Menit Target WIB (0-59)" }
        etSecond = EditText(this).apply { hint = "Detik Target WIB (0-59)" }
        etCorrectionMs = EditText(this).apply { hint = "t1CorrectionMs (contoh: 35)" }
        switchMicroJitter = Switch(this).apply {
            text = "Aktifkan variasi mikro T1 aman pada GOTCHA! (terkunci saat WAR)"
            isChecked = true
        }

        val btnSavePreset = Button(this).apply {
            text = "Simpan Konfigurasi Preset"
            setOnClickListener {
                val cfg = readFormConfig()
                presetRepo.save(cfg)
                overlayManager.updateConfig(cfg)
                Toast.makeText(this@MainActivity, "Preset ${cfg.preset.label} tersimpan", Toast.LENGTH_SHORT).show()
            }
        }

        val btnOverlayPerm = Button(this).apply {
            text = "1. Izin Overlay (Draw Over Apps)"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } else {
                    Toast.makeText(this@MainActivity, "Izin Overlay sudah aktif", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnAccessibilityPerm = Button(this).apply {
            text = "2. Aktifkan Accessibility Service Timesync"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnShowHud = Button(this).apply {
            text = "3. Tampilkan HUD, Jam WIB & Marker T1/T2"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Aktifkan izin Overlay terlebih dahulu", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val cfg = readFormConfig()
                presetRepo.save(cfg)
                overlayManager.show(cfg)
            }
        }

        container.addView(title)
        container.addView(tvSyncInfo)
        container.addView(btnSyncNow)
        container.addView(radioGroupPreset)
        container.addView(etHour)
        container.addView(etMinute)
        container.addView(etSecond)
        container.addView(etCorrectionMs)
        container.addView(switchMicroJitter)
        container.addView(btnSavePreset)
        container.addView(btnOverlayPerm)
        container.addView(btnAccessibilityPerm)
        container.addView(btnShowHud)

        scroll.addView(container)
        setContentView(scroll)
    }

    private fun loadPresetToForm(preset: TargetAppPreset) {
        val cfg = presetRepo.load(preset)
        radioGroupPreset.check(preset.ordinal + 100)
        etHour.setText(cfg.targetHour.toString())
        etMinute.setText(cfg.targetMinute.toString())
        etSecond.setText(cfg.targetSecond.toString())
        etCorrectionMs.setText(cfg.t1CorrectionMs.toString())
        switchMicroJitter.isChecked = cfg.enableGotchaMicroJitter
    }

    private fun readFormConfig(): PresetConfig {
        val selectedId = radioGroupPreset.checkedRadioButtonId
        val preset = radioGroupPreset.findViewById<RadioButton>(selectedId)?.tag as? TargetAppPreset
            ?: presetRepo.getSelectedPreset()
        val existing = presetRepo.load(preset)
        return existing.copy(
            targetHour = etHour.text.toString().toIntOrNull()?.coerceIn(0, 23) ?: existing.targetHour,
            targetMinute = etMinute.text.toString().toIntOrNull()?.coerceIn(0, 59) ?: existing.targetMinute,
            targetSecond = etSecond.text.toString().toIntOrNull()?.coerceIn(0, 59) ?: existing.targetSecond,
            t1CorrectionMs = etCorrectionMs.text.toString().toLongOrNull() ?: existing.t1CorrectionMs,
            enableGotchaMicroJitter = switchMicroJitter.isChecked
        )
    }

    private fun performInitialTimeIsSync(forceRelock: Boolean = false) {
        lifecycleScope.launch {
            val snap = withContext(Dispatchers.IO) {
                if (forceRelock) timeSync.resetLock()
                timeSync.syncFromTimeIs()
            }
            tvSyncInfo.text = if (snap.isHealthy) {
                val lockLabel = if (snap.isLocked) "TERKUNCI (±${snap.postLockToleranceMs}ms)" else "PROSES"
                "Sumber: ${snap.sourceUrl} | $lockLabel | Offset: ${snap.clockOffsetMs} ms | RTT: ${snap.rttMs} ms | Uji: ${snap.sampleCount}x"
            } else {
                "Sumber: ${snap.sourceUrl} | Status: Perlu sinkronisasi ulang"
            }
        }
    }

    private fun armPreWarmerAndService(config: PresetConfig) {
        val service = TimesyncAccessibilityService.instance
        if (service == null) {
            Toast.makeText(this, "Aktifkan Accessibility Service Timesync dulu", Toast.LENGTH_SHORT).show()
            return
        }
        service.onStatusChanged = { phase, detail ->
            overlayManager.updateHudStatus("${phase.name} • $detail")
        }

        val targetWibEpochMs = timeSync.computeNextWibTargetEpochMs(
            hour = config.targetHour,
            minute = config.targetMinute,
            second = config.targetSecond
        )

        overlayManager.updateHudStatus("STANDBY -> Pre-warm H-5..H-1")
        preWarmer.startPreWarm(
            targetPackage = config.preset.packageName,
            targetEpochMs = targetWibEpochMs,
            t1CorrectionMs = config.t1CorrectionMs,
            t1X = config.t1X,
            t1Y = config.t1Y,
            onPrewarmTick = { secRem, _ ->
                overlayManager.updateHudStatus("PRE-WARM H-$secRem (${config.preset.label})")
            },
            onPlanReady = { plan ->
                service.startWarAndGotcha(
                    plan = plan,
                    buttonBounds = config.buttonBounds,
                    enableGotchaMicroJitter = config.enableGotchaMicroJitter
                )
            }
        )
    }

    override fun onDestroy() {
        preWarmer.stop()
        overlayManager.hide()
        super.onDestroy()
    }
}
