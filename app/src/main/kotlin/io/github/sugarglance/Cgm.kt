package io.github.sugarglance

import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import kotlin.math.abs

/**
 * One glucose reading from any source. [direction] uses Nightscout's names
 * ("Flat", "SingleUp", ...; "NONE" if unknown).
 */
data class Reading(val timeMs: Long, val mgdl: Int, val direction: String = "NONE")

/** Why a source returned no readings. [shown] is the small line on the face. */
enum class CgmFailure(val shown: String) {
    NOT_SET_UP("Not set up"),
    LOGIN("Login failed"), // wrong user/password/token: needs the parent
    ACCOUNT("Check account"), // terms to accept, locked, follows nobody/several
    BLOCKED("Service refused"), // firewall, app version too old, rate limited
    NETWORK("No connection"),
    SERVER("Server error"),
    NO_DATA("No CGM data"),
}

class CgmException(val failure: CgmFailure, message: String) : Exception(message)

/** A place glucose comes from. [readings] is blocking: call it off the main thread. */
interface CgmSource {
    /** Above this the meter shows HI (Libre 500, Dexcom 400). */
    val reportableMax: Int

    /** Recent readings, any order. Throws CgmException (or IOException = no connection). */
    fun readings(): List<Reading>
}

// ---------------------------------------------------------------------------
// Turning readings into what the face shows. Same rules as the reference
// server (worker.js buildBg / bgDelta), so every source looks the same.
// ---------------------------------------------------------------------------

object CgmRules {
    const val STALE_AFTER_MS = 15 * 60_000L // no reading this fresh -> "No reading Nm"
    const val REPORTABLE_MIN = 40 // below this the meter shows LO
    private const val FUTURE_SKEW_MS = 10 * 60_000L

    private val ARROWS = mapOf(
        "DoubleUp" to "⇈", "SingleUp" to "↑", "FortyFiveUp" to "↗", "Flat" to "→",
        "FortyFiveDown" to "↘", "SingleDown" to "↓", "DoubleDown" to "⇊",
        "NOT COMPUTABLE" to "-", "RATE OUT OF RANGE" to "⇕",
    )

    private val DIRECTION_ALIASES = mapOf(
        "none" to "NONE", "doubleup" to "DoubleUp", "singleup" to "SingleUp", "fortyfiveup" to "FortyFiveUp",
        "flat" to "Flat", "fortyfivedown" to "FortyFiveDown", "singledown" to "SingleDown",
        "doubledown" to "DoubleDown", "notcomputable" to "NOT COMPUTABLE", "noncomputable" to "NOT COMPUTABLE",
        "rateoutofrange" to "RATE OUT OF RANGE",
    )

    /** Any spelling of a direction ("Flat", "flat", "NOT_COMPUTABLE") to Nightscout's name. */
    fun direction(raw: String?): String =
        DIRECTION_ALIASES[raw?.lowercase()?.replace(Regex("[\\s_-]"), "")] ?: "NONE"

    /** Dexcom's and Nightscout's numeric trends, 1 (double up) .. 7 (double down). */
    fun direction(trend: Int): String = when (trend) {
        1 -> "DoubleUp"; 2 -> "SingleUp"; 3 -> "FortyFiveUp"; 4 -> "Flat"
        5 -> "FortyFiveDown"; 6 -> "SingleDown"; 7 -> "DoubleDown"
        8 -> "NOT COMPUTABLE"; 9 -> "RATE OUT OF RANGE"; else -> "NONE"
    }

    fun interpret(all: List<Reading>, nowMs: Long, reportableMax: Int): BgResult {
        val now = Instant.ofEpochMilli(nowMs)
        // Drop what can't be a real reading; never invent a timestamp.
        val readings = all
            .filter { it.mgdl in 1..1000 && it.timeMs <= nowMs + FUTURE_SKEW_MS }
            .distinctBy { it.timeMs }
            .sortedByDescending { it.timeMs }
        val latest = readings.firstOrNull()
            ?: return BgResult("--", Detail.Fixed(CgmFailure.NO_DATA.shown), "none", now)
        val readingAt = Instant.ofEpochMilli(latest.timeMs)

        if (nowMs - latest.timeMs > STALE_AFTER_MS) {
            return BgResult("--", Detail.Since("No reading ^1", readingAt), "stale", now)
        }
        val big = when {
            latest.mgdl < REPORTABLE_MIN -> "LO"
            latest.mgdl > reportableMax -> "HI"
            else -> "${latest.mgdl}${ARROWS[latest.direction] ?: ""}"
        }
        val delta = delta(readings, reportableMax)
        val prefix = delta?.let { "$it · " } ?: ""
        return BgResult(big, Detail.Since("$prefix^1 ago", readingAt), "ok", now)
    }

    /**
     * Change from the reading closest to 5 minutes before the latest, taken
     * only from 3-8 minutes before (a gap is no change at all, not a big one).
     * Null if there's no such reading or either end is LO/HI.
     */
    fun delta(newestFirst: List<Reading>, reportableMax: Int): String? {
        val latest = newestFirst.firstOrNull() ?: return null
        fun reportable(r: Reading) = r.mgdl in REPORTABLE_MIN..reportableMax
        if (!reportable(latest)) return null
        val target = latest.timeMs - 5 * 60_000L
        val prev = newestFirst.drop(1)
            .filter { it.timeMs in (latest.timeMs - 8 * 60_000L)..(latest.timeMs - 3 * 60_000L) && reportable(it) }
            .minByOrNull { abs(it.timeMs - target) } ?: return null
        val d = latest.mgdl - prev.mgdl
        return when {
            d > 0 -> "+$d"
            d < 0 -> "$d"
            else -> "±0"
        }
    }
}

// ---------------------------------------------------------------------------
// Small HTTP helper for the sources. Blocking; the caller sets the deadline.
// ---------------------------------------------------------------------------

data class HttpReply(val code: Int, val body: String)

object Http {
    private const val TIMEOUT_MS = 8_000

    fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): HttpReply {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            useCaches = false
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) doOutput = true
        }
        try {
            if (body != null) c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..399) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return HttpReply(code, text)
        } finally {
            c.disconnect()
        }
    }
}
