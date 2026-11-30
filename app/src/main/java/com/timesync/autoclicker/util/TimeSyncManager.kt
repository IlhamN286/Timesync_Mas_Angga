package com.timesync.autoclicker.util

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** Shared WIB clock. Time.is is the manual comparison reference; BMKG NTP is the app sync transport. */
object TimeSyncManager {
    const val COMPARISON_REFERENCE_URL = "https://time.is/id/Indonesia"
    private val ntpHosts = listOf("ntp.bmkg.go.id", "time.bmkg.go.id", "jam.bmkg.go.id")
    private const val NTP_PORT = 123
    private const val PACKET_SIZE = 48
    private const val NTP_EPOCH_OFFSET_SECONDS = 2_208_988_800L
    private const val MAX_ACCEPTED_RTT_MS = 2_000L
    private const val MAX_SYNC_AGE_MS = 15L * 60L * 1_000L
    private val wibZone = TimeZone.getTimeZone("Asia/Jakarta")

    private data class Sample(val offsetMs: Long, val roundTripMs: Long, val networkDelayMs: Long)
    private data class Probe(val host: String, val sample: Sample?, val error: String?)

    @Volatile private var baseServerEpochMs = System.currentTimeMillis()
    @Volatile private var baseElapsedRealtimeMs = SystemClock.elapsedRealtime()

    @Volatile var lockedOffsetMs: Long = 0L
        private set
    @Volatile var lastRoundTripMs: Long = -1L
        private set
    @Volatile private var syncReadyFlag: Boolean = false
    @Volatile private var lastSuccessfulSyncElapsedMs: Long = 0L

    /** A successful sync expires after 15 minutes; stale offsets cannot arm WAR. */
    val isSyncReady: Boolean
        get() {
            if (syncReadyFlag &&
                SystemClock.elapsedRealtime() - lastSuccessfulSyncElapsedMs > MAX_SYNC_AGE_MS
            ) {
                syncReadyFlag = false
            }
            return syncReadyFlag
        }

    fun initializeWithOffset(@Suppress("UNUSED_PARAMETER") savedOffsetMs: Long) {
        // Never trust a persisted offset after process/device restart.
        syncReadyFlag = false
        lastSuccessfulSyncElapsedMs = 0L
        lockedOffsetMs = 0L
        lastRoundTripMs = -1L
        baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
        baseServerEpochMs = System.currentTimeMillis()
    }

    fun currentWibEpochMs(): Long =
        baseServerEpochMs + (SystemClock.elapsedRealtime() - baseElapsedRealtimeMs)

    fun formatWib(epochMs: Long = currentWibEpochMs()): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply { timeZone = wibZone }.format(epochMs)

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
        // Never let a slightly-past target become an immediate unplanned WAR.
        // Apply calibration first, then roll forward if the corrected instant has passed.
        var targetEpochMs = cal.timeInMillis + correctionMs
        if (targetEpochMs <= nowWib) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
            targetEpochMs = cal.timeInMillis + correctionMs
        }
        return targetEpochMs
    }

    suspend fun syncWithBmkgNtp(): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            // BMKG documents these names as its NTP service addresses; they are not
            // guaranteed to be independent clocks or independently reachable networks.
            // Probe all names once, then retry a responding host to obtain repeat samples.
            val probes = ntpHosts.map { queryNtp(it) }.toMutableList()
            val respondingHosts = probes.filter { probe ->
                probe.sample?.roundTripMs in 0L..MAX_ACCEPTED_RTT_MS
            }.map { it.host }.distinct()
            repeat(2) { retryIndex ->
                val validCount = probes.count { probe ->
                    probe.sample?.roundTripMs in 0L..MAX_ACCEPTED_RTT_MS
                }
                if (validCount < 3 && respondingHosts.isNotEmpty()) {
                    probes += queryNtp(respondingHosts[retryIndex % respondingHosts.size])
                }
            }
            val validProbes = probes.filter { probe ->
                probe.sample?.roundTripMs in 0L..MAX_ACCEPTED_RTT_MS
            }
            val samples = validProbes.mapNotNull { it.sample }
            val distinctHosts = validProbes.map { it.host }.distinct().size
            if (samples.size < 3 || distinctHosts < 2) {
                val details = probes.filter { it.sample == null }
                    .joinToString("; ") { "${it.host}: ${it.error ?: "tidak merespons"}" }
                throw IllegalStateException(
                    "Sinkronisasi membutuhkan minimal 3 sampel valid dari 2 host NTP. " +
                        "Diperoleh ${samples.size} sampel dari ${distinctHosts} host. " +
                        details.ifBlank { "Respons terlalu lambat atau tidak konsisten." }
                )
            }
            val offsets = samples.map { it.offsetMs }.sorted()
            if ((offsets.last() - offsets.first()) > 500L) {
                throw IllegalStateException("Hasil server NTP BMKG belum konsisten (rentang offset > 500 ms). Coba sinkronisasi ulang.")
            }
            val median = if (offsets.size % 2 == 0) {
                (offsets[offsets.size / 2 - 1] + offsets[offsets.size / 2]) / 2L
            } else offsets[offsets.size / 2]
            if (abs(median) > 60_000L) {
                throw IllegalStateException("Selisih jam perangkat terlalu besar (${median} ms). Periksa jam sistem perangkat.")
            }
            lockedOffsetMs = median
            lastRoundTripMs = samples.minOf { it.roundTripMs }
            baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
            baseServerEpochMs = System.currentTimeMillis() + median
            lastSuccessfulSyncElapsedMs = SystemClock.elapsedRealtime()
            syncReadyFlag = true
            median
        }
    }

    private fun queryNtp(host: String): Probe {
        val result = runCatching {
            val address = InetAddress.getByName(host)
            val request = ByteArray(PACKET_SIZE)
            request[0] = 0x23 // LI=0, VN=4, client mode

            DatagramSocket().use { socket ->
                socket.soTimeout = 1_800
                val t1Wall = System.currentTimeMillis()
                val t1Mono = SystemClock.elapsedRealtime()
                writeTimestamp(request, 40, t1Wall)
                socket.send(DatagramPacket(request, request.size, address, NTP_PORT))
                val response = ByteArray(PACKET_SIZE)
                val responsePacket = DatagramPacket(response, response.size)
                socket.receive(responsePacket)
                require(responsePacket.length >= PACKET_SIZE) { "Paket NTP tidak lengkap dari $host" }
                // RFC 5905: server must echo the client's transmit timestamp as its originate timestamp.
                require((0 until 8).all { response[24 + it] == request[40 + it] }) {
                    "Originate timestamp tidak cocok dari $host"
                }
                val rtt = (SystemClock.elapsedRealtime() - t1Mono).coerceAtLeast(0L)
                // Derive receive wall time from monotonic RTT to avoid wall-clock jumps.
                val t4Wall = t1Wall + rtt
                val mode = response[0].toInt() and 0x7
                val leapIndicator = (response[0].toInt() ushr 6) and 0x3
                val stratum = response[1].toInt() and 0xff
                require(leapIndicator != 3) { "Server NTP belum tersinkron dari $host" }
                require(mode == 4 || mode == 5) { "Mode NTP tidak valid dari $host" }
                require(stratum in 1..15) { "Stratum NTP tidak valid dari $host" }
                val t2 = readTimestamp(response, 32)
                val t3 = readTimestamp(response, 40)
                require(t2 > 0L && t3 >= t2) { "Timestamp NTP tidak valid dari $host" }
                val serverProcessing = t3 - t2
                val networkDelay = (rtt - serverProcessing).coerceAtLeast(0L)
                val offset = ((t2 - t1Wall) + (t3 - t4Wall)) / 2L
                Sample(offset, rtt, networkDelay)
            }
        }
        return result.fold(
            onSuccess = { Probe(host, it, null) },
            onFailure = { Probe(host, null, it.message ?: it.javaClass.simpleName) }
        )
    }

    private fun readTimestamp(packet: ByteArray, offset: Int): Long {
        val seconds = ((packet[offset].toLong() and 0xffL) shl 24) or
            ((packet[offset + 1].toLong() and 0xffL) shl 16) or
            ((packet[offset + 2].toLong() and 0xffL) shl 8) or
            (packet[offset + 3].toLong() and 0xffL)
        val fraction = ((packet[offset + 4].toLong() and 0xffL) shl 24) or
            ((packet[offset + 5].toLong() and 0xffL) shl 16) or
            ((packet[offset + 6].toLong() and 0xffL) shl 8) or
            (packet[offset + 7].toLong() and 0xffL)
        return (seconds - NTP_EPOCH_OFFSET_SECONDS) * 1_000L + ((fraction * 1_000L) ushr 32)
    }

    private fun writeTimestamp(packet: ByteArray, offset: Int, epochMs: Long) {
        val seconds = epochMs / 1_000L + NTP_EPOCH_OFFSET_SECONDS
        val fraction = ((epochMs % 1_000L) * 0x1_0000_0000L) / 1_000L
        packet[offset] = (seconds ushr 24).toByte()
        packet[offset + 1] = (seconds ushr 16).toByte()
        packet[offset + 2] = (seconds ushr 8).toByte()
        packet[offset + 3] = seconds.toByte()
        packet[offset + 4] = (fraction ushr 24).toByte()
        packet[offset + 5] = (fraction ushr 16).toByte()
        packet[offset + 6] = (fraction ushr 8).toByte()
        packet[offset + 7] = fraction.toByte()
    }
}
