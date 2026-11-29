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

    fun initializeWithOffset(savedOffsetMs: Long) {
        lockedOffsetMs = savedOffsetMs.coerceIn(-60_000L, 60_000L)
        baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
        baseServerEpochMs = System.currentTimeMillis() + lockedOffsetMs
    }

    fun currentWibEpochMs(): Long {
        val elapsedDelta = SystemClock.elapsedRealtime() - baseElapsedRealtimeMs
        return baseServerEpochMs + elapsedDelta
    }

    fun formatWib(epochMs: Long = currentWibEpochMs()): String {
        val sdf = SimpleDateFormat("HH:mm:ss:SSS", Locale.US)
        sdf.timeZone = wibZone
        return sdf.format(epochMs)
    }

    fun computeTargetEpochMs(targetTimeText: String, correctionMs: Long): Long {
        val parts = targetTimeText.trim().split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 12
        val minute = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        val second = parts.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        val millis = parts.getOrNull(3)?.toIntOrNull()?.coerceIn(0, 999) ?: 0

        val nowWib = currentWibEpochMs()
        val cal = Calendar.getInstance(wibZone).apply {
            timeInMillis = nowWib
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, millis)
        }

        // Jika target sudah lewat lebih dari 15 detik, arahkan ke hari berikutnya
        if (cal.timeInMillis + 15_000L < nowWib) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis + correctionMs
    }

    suspend fun syncWithTimeIs(): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val t0 = SystemClock.elapsedRealtime()
            val url = URL("https://time.is/id/Jakarta")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 4000
                readTimeout = 4000
                setRequestProperty("User-Agent", "Timesync/3.0")
            }
            conn.connect()
            val t1 = SystemClock.elapsedRealtime()
            val serverDateHeader = conn.headerFields["Date"]?.firstOrNull()
                ?: throw IllegalStateException("Header Date tidak ditemukan")
            conn.disconnect()

            val httpFormat = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
            val parsedServerMs = httpFormat.parse(serverDateHeader)?.time
                ?: throw IllegalStateException("Gagal parsing waktu server")

            val rttHalf = (t1 - t0) / 2L
            val estimatedServerNow = parsedServerMs + rttHalf + 500L
            val localSystemNow = System.currentTimeMillis()
            val cleanOffset = (estimatedServerNow - localSystemNow).coerceIn(-30_000L, 30_000L)

            lockedOffsetMs = cleanOffset
            baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
            baseServerEpochMs = estimatedServerNow
            cleanOffset
        }
    }
}
