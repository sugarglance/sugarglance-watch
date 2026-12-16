package io.github.sugarglance

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/**
 * The small grey line above the number. Either fixed words, or words with a
 * live counter: "^1" is replaced by the time since [since] and keeps ticking
 * on the face between fetches ("3m ago", "No reading 23m").
 */
sealed interface Detail {
    data class Fixed(val text: String) : Detail
    data class Since(val template: String, val since: Instant) : Detail
}

/**
 * What to show. [big] is either a current reading ("142↑", "LO", "HI") or
 * "--". It is never an old number. [detail] says how old the reading is, or
 * why there is no number. [status] is for the log.
 */
data class BgResult(val big: String, val detail: Detail, val status: String, val fetchedAt: Instant) {
    /**
     * The reading as a number, for the face's colors: LO counts as 39, HI as
     * 501. 0 means there is no current reading (the face draws it white).
     */
    val value: Int
        get() = when {
            big == "LO" -> 39
            big == "HI" -> 501
            else -> big.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
}

private const val TIMEOUT_MS = 5_000
private const val CGM_TIMEOUT_MS = 20_000L
private const val MAX_LEN = 7 // longest real answer is ~5 ("142↑"); anything longer is not ours

private data class Reply(
    val code: Int,
    val body: String,
    val status: String?,
    val readingMs: Long?,
    val delta: String?,
)

// "+4", "-12", "±0" and nothing else: it ends up in the template, where a
// stray "^" would be read as a placeholder.
private val DELTA = Regex("""^(\+\d{1,3}|-\d{1,3}|±0)$""")

object BgFetcher {

    // Fetches run here, detached from the caller, so the 5-second deadline is
    // hard: a blocked DNS lookup or socket can't hold the complication hostage.
    // SupervisorJob: one failed fetch (e.g. DNS error during a network blip)
    // must not cancel the scope, or every later fetch dies instantly with
    // "No connection" even while online, until the process restarts.
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The current glucose, from wherever this watch is set up to get it.
     * Never throws. Every failure becomes "--" with the reason underneath.
     */
    suspend fun fetch(source: String): BgResult {
        val settings = Settings.current
        return when (settings.source) {
            null -> BgResult("--", Detail.Fixed(CgmFailure.NOT_SET_UP.shown), "not-set-up", Instant.now())
                .also { Log.i(TAG, "fetch source=$source: not set up yet (run the installer)") }
            SourceKind.SERVER -> fetchServer(source, settings.url, settings.token)
            else -> fetchCgm(source, settings)
        }
    }

    /** Nightscout, Dexcom Share or LibreLinkUp: readings in, the same face out. */
    private suspend fun fetchCgm(source: String, settings: WatchSettings): BgResult {
        val started = SystemClock.elapsedRealtime()
        val cgm = cgmSource(App.context, settings)!!
        val request = io.async { cgm.readings() }
        // A login plus a read can take a few round trips; still bounded.
        val outcome = withTimeoutOrNull(CGM_TIMEOUT_MS) { runCatching { request.await() } }
        if (outcome == null) request.cancel()
        val now = Instant.now()
        val result = when {
            outcome == null -> noNumber(CgmFailure.NETWORK.shown, "timeout", now)
            outcome.isFailure -> when (val e = outcome.exceptionOrNull()) {
                is CgmException -> noNumber(e.failure.shown, "${e.failure}: ${e.message}", now)
                else -> noNumber(CgmFailure.NETWORK.shown, e?.javaClass?.simpleName ?: "error", now)
            }
            else -> CgmRules.interpret(outcome.getOrThrow(), now.toEpochMilli(), cgm.reportableMax)
        }
        Log.i(
            TAG,
            "fetch source=$source via=${settings.source?.id} at=$now result=${result.big} status=${result.status} " +
                "detail=\"${describe(result.detail)}\" latencyMs=${SystemClock.elapsedRealtime() - started}",
        )
        return result
    }

    /** Your own server: GET <url>/bg (see README, "The server"). */
    private suspend fun fetchServer(source: String, baseUrl: String, token: String): BgResult {
        val started = SystemClock.elapsedRealtime()
        var connection: HttpURLConnection? = null

        val request = io.async {
            val c = (URL("$baseUrl/bg").openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Authorization", "Bearer $token") // header, not URL: stays out of logs
            }
            connection = c
            try {
                val code = c.responseCode
                val body = if (code == 200) c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } else ""
                Reply(
                    code,
                    body,
                    c.getHeaderField("X-BG-Status"),
                    c.getHeaderField("X-BG-Reading-Ms")?.toLongOrNull(),
                    c.getHeaderField("X-BG-Delta")?.trim()?.takeIf { DELTA.matches(it) },
                )
            } finally {
                c.disconnect()
            }
        }

        val outcome = withTimeoutOrNull(TIMEOUT_MS.toLong()) { runCatching { request.await() } }
        if (outcome == null) {
            request.cancel()
            connection?.disconnect() // unblocks a read that is still waiting
        }
        val latencyMs = SystemClock.elapsedRealtime() - started
        val now = Instant.now()

        val result = when {
            outcome == null -> noNumber("No connection", "timeout", now)
            outcome.isFailure -> noNumber(
                "No connection",
                outcome.exceptionOrNull()?.javaClass?.simpleName ?: "error",
                now,
            )
            else -> interpret(outcome.getOrThrow(), now)
        }

        Log.i(
            TAG,
            "fetch source=$source at=$now result=${result.big} status=${result.status} " +
                "detail=\"${describe(result.detail)}\" latencyMs=$latencyMs",
        )
        return result
    }

    private fun interpret(reply: Reply, now: Instant): BgResult {
        if (reply.code == 401 || reply.code == 403) return noNumber("Bad token", "http ${reply.code}", now)
        if (reply.code != 200) return noNumber("Server error", "http ${reply.code}", now)

        val text = reply.body.trim()
        if (text.isEmpty() || text.length > MAX_LEN || text.any { it.isISOControl() }) {
            return noNumber("Server error", "unexpected body (${reply.body.length} chars)", now)
        }
        val readingAt = reply.readingMs?.let(Instant::ofEpochMilli)

        return when (reply.status) {
            "ok" -> {
                val prefix = reply.delta?.let { "$it · " } ?: ""
                BgResult(
                    text,
                    if (readingAt != null) Detail.Since("$prefix^1 ago", readingAt) else Detail.Fixed(reply.delta ?: ""),
                    "ok",
                    now,
                )
            }
            "stale" -> BgResult(
                "--",
                if (readingAt != null) Detail.Since("No reading ^1", readingAt) else Detail.Fixed("No reading"),
                "stale",
                now,
            )
            "offline" -> BgResult("--", Detail.Fixed("Bridge offline"), "offline", now)
            "none" -> BgResult("--", Detail.Fixed("No CGM data"), "none", now)
            // Worker without the status header: trust only a real reading.
            else -> if (text.first().isDigit() || text == "LO" || text == "HI") {
                BgResult(text, Detail.Fixed(""), "ok-legacy", now)
            } else {
                BgResult("--", Detail.Fixed("No reading"), "legacy:$text", now)
            }
        }
    }

    private fun noNumber(why: String, logReason: String, now: Instant) =
        BgResult("--", Detail.Fixed(why), "error:$logReason", now)

    fun describe(d: Detail) = when (d) {
        is Detail.Fixed -> d.text
        is Detail.Since -> "${d.template} since ${d.since}"
    }
}
