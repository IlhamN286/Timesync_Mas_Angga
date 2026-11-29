package com.timesync.autoclicker.util

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object TimeSyncManager {
    private val wibZone: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")

    @Volatile
    private var baseServerEpochMs: Long = System.currentTimeMillis()

    @Volatile
    private var baseElapsedRealtimeMs: Long = SystemClock.elapsedRealtime()

    @Volatile
    var lockedOffsetMs: Long = 0L
        private set

    @Volatile
    var isSyncReady: Boolean = false
        private set

    fun initializeWithOffset(savedOffsetMs: Long) {
        isSyncReady = false
        lockedOffsetMs = savedOffsetMs.coerceIn(-60_000L, 60_000L)
        baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
        baseServerEpochMs = System.currentTimeMillis() + lockedOffsetMs
    }

    fun currentWibEpochMs(): Long {
        val elapsedDelta = SystemClock.elapsedRealtime() - baseElapsedRealtimeMs
        return baseServerEpochMs + elapsedDelta
    }

    fun formatWib(epochMs: Long = currentWibEpochMs()): String {
        val sdf = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        sdf.timeZone = wibZone
        return sdf.format(epochMs)
    }

    fun computeTargetEpochMs(targetTimeText: String, correctionMs: Long): Long {
        val parts = targetTimeText.trim().split(":")
        require(parts.size == 4) { "Format jam harus HH:mm:ss:SSS" }
        val values = parts.map { it.toIntOrNull() ?: throw IllegalArgumentException("Format jam tidak valid") }
        val (hour, minute, second, millis) = values
        require(hour in 0..23 && minute in 0..59 && second in 0..59 && millis in 0..999) {
            "Jam harus berada dalam rentang HH 00-23, mm/ss 00-59, dan SSS 000-999"
        }

        val nowWib = currentWibEpochMs()
        val cal = Calendar.getInstance(wibZone).apply {
            timeInMillis = nowWib
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, millis)
        }

        // Jika target sudah lewat lebih dari 15 detik, arahkan ke hari berikutnya.
        if (cal.timeInMillis + 15_000L < nowWib) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis + correctionMs
    }

    suspend fun syncWithTimeIs(): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            data class Probe(val offsetMs: Long, val roundTripMs: Long)
            val probes = mutableListOf<Probe>()
            repeat(3) {
                val t0 = SystemClock.elapsedRealtime()
                val conn = (URL("https://time.is/id/Jakarta").openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    connectTimeout = 4000
                    readTimeout = 4000
                    useCaches = false
                    setRequestProperty("User-Agent", "Timesync/3.0")
                }
                try {
                    conn.connect()
                    val t1 = SystemClock.elapsedRealtime()
                    val dateHeader = conn.getHeaderFieldDate("Date", -1L)
                    if (dateHeader > 0L) {
                        // HTTP Date has one-second precision; 500ms estimates the middle of that second.
                        val estimatedServerAtResponse = dateHeader + 500L + ((t1 - t0) / 2L)
                        val localAtResponse = System.currentTimeMillis()
                        probes += Probe(estimatedServerAtResponse - localAtResponse, t1 - t0)
                    }
                } finally {
                    conn.disconnect()
                }
            }
            val best = probes.minByOrNull { it.roundTripMs }
                ?: throw IllegalStateException("Server tidak memberikan header waktu yang valid")
            if (kotlin.math.abs(best.offsetMs) > 30_000L) {
                throw IllegalStateException("Selisih jam perangkat terlalu besar (${best.offsetMs} ms). Periksa jam dan zona waktu perangkat.")
            }
            lockedOffsetMs = best.offsetMs
            isSyncReady = true
            baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
            baseServerEpochMs = System.currentTimeMillis() + lockedOffsetMs
            lockedOffsetMs
        }
    }
}
