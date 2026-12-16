package io.github.sugarglance

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Small persistent store for login sessions and hold-offs. */
interface SessionStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

/** SessionStore on the watch: values encrypted with SecureBox (tokens are secrets). */
class SecureSessionStore(context: Context) : SessionStore {
    private val prefs = context.getSharedPreferences("cgm_sessions", Context.MODE_PRIVATE)
    override fun get(key: String): String? =
        prefs.getString(key, null)?.let { runCatching { SecureBox.open(it) }.getOrNull() }
    override fun put(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, SecureBox.seal(value)) }.apply()
    }
    fun clear() = prefs.edit().clear().apply()
}

private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
internal fun sha1Hex(s: String) = hex(MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8)))
internal fun sha256Hex(s: String) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))

/**
 * After a login is refused for a reason a retry can't fix (wrong password,
 * terms to accept, lockout, rate limit), stop trying for this long. Retrying
 * a bad password every 5 minutes is how a Dexcom or LibreView account gets
 * locked. Saving new settings clears it.
 */
private const val LOGIN_HOLDOFF_MS = 30 * 60_000L

private class HoldOff(private val store: SessionStore, private val prefix: String) {
    fun check(nowMs: Long = System.currentTimeMillis()) {
        val until = store.get("$prefix.holdUntil")?.toLongOrNull() ?: return
        if (until <= nowMs) return
        val failure = CgmFailure.entries.firstOrNull { it.name == store.get("$prefix.holdFailure") } ?: CgmFailure.LOGIN
        throw CgmException(failure, "login held off ${(until - nowMs + 59_999) / 60_000} more min after: ${store.get("$prefix.holdWhy")}")
    }

    fun start(e: CgmException) {
        if (e.failure !in setOf(CgmFailure.LOGIN, CgmFailure.ACCOUNT, CgmFailure.BLOCKED)) return
        store.put("$prefix.holdUntil", (System.currentTimeMillis() + LOGIN_HOLDOFF_MS).toString())
        store.put("$prefix.holdFailure", e.failure.name)
        store.put("$prefix.holdWhy", e.message?.take(200))
    }
}

// ===========================================================================
// Nightscout
// ===========================================================================

/**
 * Any Nightscout site. [token] may be an access token ("name-0123456789abcdef",
 * sent as ?token=) or the site's API secret (sent SHA-1 hashed in api-secret),
 * or empty for a site that's readable without one.
 */
class NightscoutSource(private val url: String, private val token: String) : CgmSource {
    override val reportableMax = 500

    override fun readings(): List<Reading> {
        val headers = mutableMapOf("Accept" to "application/json")
        var query = "count=24"
        when {
            token.isEmpty() -> Unit
            ACCESS_TOKEN.matches(token) -> query += "&token=" + URLEncoder.encode(token, "UTF-8")
            else -> headers["api-secret"] = sha1Hex(token)
        }
        val r = Http.request("GET", "$url/api/v1/entries/sgv.json?$query", headers)
        return when (r.code) {
            200 -> parse(r.body)
            401, 403 -> throw CgmException(CgmFailure.LOGIN, "nightscout http ${r.code}")
            404 -> throw CgmException(CgmFailure.SERVER, "nightscout 404: check the site address")
            else -> throw CgmException(CgmFailure.SERVER, "nightscout http ${r.code}")
        }
    }

    companion object {
        private val ACCESS_TOKEN = Regex("^[A-Za-z0-9_.]+-[0-9a-f]{16}$")

        /** Nightscout's entries JSON: [{"sgv":142,"date":1765...,"direction":"Flat"}, ...]. */
        fun parse(json: String): List<Reading> {
            val arr = runCatching { JSONArray(json) }.getOrNull()
                ?: throw CgmException(CgmFailure.SERVER, "nightscout: not a JSON list")
            return (0 until arr.length()).mapNotNull { i ->
                val e = arr.optJSONObject(i) ?: return@mapNotNull null
                if (e.has("type") && e.optString("type") != "sgv") return@mapNotNull null
                val sgv = e.optInt("sgv", -1).takeIf { it > 0 } ?: return@mapNotNull null
                val time = e.optLong("date", 0L).takeIf { it > 0 }
                    ?: e.optLong("mills", 0L).takeIf { it > 0 } ?: return@mapNotNull null
                val direction = if (e.has("direction")) CgmRules.direction(e.optString("direction"))
                else CgmRules.direction(e.optInt("trend", 0))
                Reading(time, sgv, direction)
            }
        }
    }
}

// ===========================================================================
// Dexcom Share (the "Follow" sharing service). Unofficial; uses the Dexcom
// account of the person wearing the sensor, with Share turned on in their app.
// ===========================================================================

class DexcomShareSource(
    private val username: String,
    private val password: String,
    region: String,
    private val store: SessionStore,
) : CgmSource {
    override val reportableMax = 400

    private val base = when (region) {
        "ous" -> "https://shareous1.dexcom.com/ShareWebServices/Services"
        "jp" -> "https://share.dexcom.jp/ShareWebServices/Services"
        else -> "https://share2.dexcom.com/ShareWebServices/Services"
    }
    private val holdOff = HoldOff(store, "dexcom")

    override fun readings(): List<Reading> {
        for (attempt in 0..1) {
            val session = store.get(SESSION) ?: login()
            val r = Http.request(
                "POST",
                "$base/Publisher/ReadPublisherLatestGlucoseValues",
                HEADERS,
                JSONObject().put("sessionId", session).put("minutes", 60).put("maxCount", 12).toString(),
            )
            if (r.code == 200) return parse(r.body)
            // An expired session comes back as a 500 naming it; log in again once.
            if (attempt == 0 && Regex("Session(IdNotFound|NotValid)", RegexOption.IGNORE_CASE).containsMatchIn(r.body)) {
                store.put(SESSION, null)
                continue
            }
            throw CgmException(CgmFailure.SERVER, "dexcom read http ${r.code} ${r.body.take(120)}")
        }
        throw CgmException(CgmFailure.SERVER, "dexcom: session kept expiring")
    }

    private fun login(): String {
        holdOff.check()
        try {
            val accountId = post(
                "General/AuthenticatePublisherAccount",
                JSONObject().put("accountName", username).put("password", password).put("applicationId", APP_ID),
            )
            val session = post(
                "General/LoginPublisherAccountById",
                JSONObject().put("accountId", accountId).put("password", password).put("applicationId", APP_ID),
            )
            if (session.isEmpty() || session == NULL_ID) throw CgmException(CgmFailure.LOGIN, "dexcom: login refused")
            store.put(SESSION, session)
            return session
        } catch (e: CgmException) {
            holdOff.start(e)
            throw e
        }
    }

    /** POSTs and returns the bare quoted string Dexcom answers with. */
    private fun post(path: String, body: JSONObject): String {
        val r = Http.request("POST", "$base/$path", HEADERS, body.toString())
        if (r.code != 200) throw loginError(r)
        return r.body.trim().trim('"')
    }

    companion object {
        private const val APP_ID = "d89443d2-327c-4a6f-89e5-496bbb0317db"
        private const val NULL_ID = "00000000-0000-0000-0000-000000000000"
        private const val SESSION = "dexcom.session"
        private val HEADERS = mapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "User-Agent" to "Dexcom Share/3.0.2.11 CFNetwork/711.2.23 Darwin/14.0.0",
        )

        /** Sensor states Dexcom sends in the Value field. Not glucose: never show them as a number. */
        private val SENSOR_STATES = setOf(0, 1, 2, 3, 5, 6, 9, 10, 12)

        fun loginError(r: HttpReply): CgmException {
            val code = runCatching { JSONObject(r.body).optString("Code") }.getOrDefault("")
            return when {
                code.contains("PasswordInvalid", true) || code.contains("AccountNotFound", true) ||
                    code.contains("InvalidArgument", true) -> CgmException(CgmFailure.LOGIN, "dexcom: $code")
                code.contains("MaxAttempts", true) || code.contains("Locked", true) ->
                    CgmException(CgmFailure.ACCOUNT, "dexcom: $code")
                r.code == 429 -> CgmException(CgmFailure.BLOCKED, "dexcom: rate limited")
                else -> CgmException(CgmFailure.SERVER, "dexcom http ${r.code} ${code.ifEmpty { r.body.take(120) }}")
            }
        }

        /** Dexcom's readings: [{"WT":"Date(1765...)","Value":142,"Trend":"Flat"}, ...]. */
        fun parse(json: String): List<Reading> {
            val arr = runCatching { JSONArray(json) }.getOrNull()
                ?: throw CgmException(CgmFailure.SERVER, "dexcom: not a JSON list")
            return (0 until arr.length()).mapNotNull { i ->
                val e = arr.optJSONObject(i) ?: return@mapNotNull null
                val value = e.optInt("Value", -1).takeIf { it >= 0 } ?: return@mapNotNull null
                if (value in SENSOR_STATES) return@mapNotNull null
                val time = parseDate(e.optString("WT").ifEmpty { e.optString("ST") }) ?: return@mapNotNull null
                val trend = e.opt("Trend")
                val direction = if (trend is Number) CgmRules.direction(trend.toInt())
                else CgmRules.direction(trend?.toString())
                Reading(time, value, direction)
            }
        }

        /** "Date(1765612345000)", "/Date(1765612345000-0500)/" or ISO with a zone. Null if unparseable. */
        fun parseDate(s: String): Long? {
            Regex("Date\\((-?\\d+)").find(s)?.let { return it.groupValues[1].toLongOrNull() }
            return runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
        }
    }
}

// ===========================================================================
// LibreLinkUp (the follower service for FreeStyle Libre). Unofficial; uses a
// LibreLinkUp follower account that has accepted the sensor wearer's invite.
// Ported from the reference server (worker.js), including its fixes.
// ===========================================================================

class LibreLinkUpSource(
    private val email: String,
    private val password: String,
    private val patientIdSetting: String,
    private val store: SessionStore,
) : CgmSource {
    override val reportableMax = 500

    private val holdOff = HoldOff(store, "libre")

    override fun readings(): List<Reading> {
        var session = session(fresh = false)
        for (attempt in 0..1) {
            try {
                val patient = patientId(session)
                return parseGraph(get(session, "/llu/connections/${URLEncoder.encode(patient, "UTF-8")}/graph"))
            } catch (e: CgmException) {
                if (e.failure != CgmFailure.LOGIN || attempt > 0 || e.message?.contains("401") != true) throw e
                session = session(fresh = true) // token revoked: log in once more
            }
        }
        throw CgmException(CgmFailure.LOGIN, "libre: still unauthorized after a fresh login")
    }

    private data class Session(val token: String, val accountIdHash: String, val base: String, val expiresMs: Long, val patientId: String?)

    private fun session(fresh: Boolean): Session {
        if (!fresh) {
            store.get(SESSION)?.let { raw ->
                runCatching {
                    val o = JSONObject(raw)
                    Session(o.getString("token"), o.getString("acct"), o.getString("base"), o.getLong("exp"), o.optString("patient").ifEmpty { null })
                }.getOrNull()?.takeIf { it.expiresMs - System.currentTimeMillis() > 60 * 60_000L }?.let { return it }
            }
        }
        holdOff.check()
        val s = try {
            login()
        } catch (e: CgmException) {
            holdOff.start(e)
            throw e
        }
        save(s)
        return s
    }

    private fun save(s: Session) = store.put(
        SESSION,
        JSONObject().put("token", s.token).put("acct", s.accountIdHash).put("base", s.base)
            .put("exp", s.expiresMs).put("patient", s.patientId ?: "").toString(),
    )

    private fun login(): Session {
        var base = GLOBAL_BASE
        repeat(2) {
            val r = Http.request(
                "POST",
                "$base/llu/auth/login",
                headers(null),
                JSONObject().put("email", email).put("password", password).toString(),
            )
            val body = read(r, "login")
            when (body.optInt("status", -1)) {
                0 -> Unit
                2 -> throw CgmException(CgmFailure.LOGIN, "libre: email or password rejected")
                4 -> throw CgmException(CgmFailure.ACCOUNT, "libre: open the LibreLinkUp app and accept the new terms")
                else -> throw CgmException(CgmFailure.SERVER, "libre: login status ${body.optInt("status")}")
            }
            val data = body.optJSONObject("data") ?: throw CgmException(CgmFailure.SERVER, "libre: login had no data")
            if (data.optBoolean("redirect")) {
                base = regionBase(data.optString("region"))
                return@repeat
            }
            val token = data.optJSONObject("authTicket")?.optString("token").orEmpty()
            val userId = data.optJSONObject("user")?.optString("id").orEmpty()
            if (token.isEmpty() || userId.isEmpty()) throw CgmException(CgmFailure.SERVER, "libre: login returned no token")
            val expiresSec = data.optJSONObject("authTicket")?.optLong("expires", 0L) ?: 0L
            return Session(
                token = token,
                accountIdHash = sha256Hex(userId),
                base = base,
                // Unknown expiry: assume a day; a 401 triggers a fresh login anyway.
                expiresMs = if (expiresSec > 0) expiresSec * 1000 else System.currentTimeMillis() + 24 * 3600_000L,
                patientId = null,
            )
        }
        throw CgmException(CgmFailure.SERVER, "libre: login redirected more than once")
    }

    private fun patientId(s: Session): String {
        patientIdSetting.ifEmpty { null }?.let { return it }
        s.patientId?.let { return it }
        val list = get(s, "/llu/connections") as? JSONArray
            ?: throw CgmException(CgmFailure.SERVER, "libre: connections not a list")
        when (list.length()) {
            0 -> throw CgmException(CgmFailure.ACCOUNT, "libre: this account follows nobody (accept the invite in LibreLinkUp)")
            1 -> Unit
            else -> throw CgmException(CgmFailure.ACCOUNT, "libre: this account follows ${list.length()} people; set patientId")
        }
        val id = list.getJSONObject(0).getString("patientId")
        save(s.copy(patientId = id))
        return id
    }

    private fun get(s: Session, path: String): Any {
        val body = read(Http.request("GET", "${s.base}$path", headers(s)), path)
        if (body.optInt("status", -1) != 0) throw CgmException(CgmFailure.SERVER, "libre: $path status ${body.optInt("status")}")
        return body.opt("data") ?: throw CgmException(CgmFailure.SERVER, "libre: $path had no data")
    }

    private fun headers(s: Session?) = buildMap {
        put("Content-Type", "application/json")
        put("Accept", "application/json")
        put("Cache-Control", "no-cache")
        // Without a User-Agent, LibreView's firewall answers with an HTML 403.
        put("User-Agent", USER_AGENT)
        put("product", "llu.android")
        put("version", VERSION)
        if (s != null) {
            put("Authorization", "Bearer ${s.token}")
            put("Account-Id", s.accountIdHash)
        }
    }

    companion object {
        private const val GLOBAL_BASE = "https://api.libreview.io"
        private const val VERSION = "4.16.0" // LibreView refuses versions below its minimum (status 920)
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile) LibreLinkUp"
        private const val SESSION = "libre.session"

        fun regionBase(region: String?): String {
            val r = region?.trim()?.lowercase().orEmpty()
            if (r.isEmpty()) return GLOBAL_BASE
            if (!r.matches(Regex("^[a-z0-9]+$"))) throw CgmException(CgmFailure.SERVER, "libre: bad region \"$region\"")
            return "https://api-$r.libreview.io"
        }

        /** Turns transport-level failures into coded errors; returns the JSON body. */
        fun read(r: HttpReply, what: String): JSONObject {
            val body = runCatching { JSONObject(r.body) }.getOrNull()
            if (r.code == 429 || body?.optInt("status") == 429) throw CgmException(CgmFailure.BLOCKED, "libre $what: rate limited")
            if (body?.optInt("status") == 920) throw CgmException(CgmFailure.BLOCKED, "libre $what: app version too old for LibreView")
            if (r.code == 401) throw CgmException(CgmFailure.LOGIN, "libre $what: http 401")
            // An HTML page instead of JSON: a firewall refused the request before LibreView saw it.
            if (body == null && r.body.trimStart().startsWith("<")) throw CgmException(CgmFailure.BLOCKED, "libre $what: http ${r.code} html page")
            val message = body?.optJSONObject("data")?.optString("message").orEmpty() +
                body?.optJSONObject("error")?.optString("message").orEmpty()
            if (message.contains("locked", true)) throw CgmException(CgmFailure.ACCOUNT, "libre $what: account locked")
            if (r.code !in 200..299 || body == null) throw CgmException(CgmFailure.SERVER, "libre $what: http ${r.code}")
            return body
        }

        /** The graph: the live reading (with a trend arrow) plus ~12 h of history (no trend). */
        fun parseGraph(data: Any): List<Reading> {
            val o = data as? JSONObject ?: throw CgmException(CgmFailure.SERVER, "libre: graph not an object")
            val conn = o.optJSONObject("connection")
            val live = conn?.optJSONObject("glucoseMeasurement") ?: conn?.optJSONObject("glucoseItem")
            val history = o.optJSONArray("graphData") ?: JSONArray()
            val items = buildList {
                live?.let(::add) // first, so it wins a duplicate timestamp
                for (i in 0 until history.length()) history.optJSONObject(i)?.let(::add)
            }
            return items.mapNotNull { m ->
                val time = parseTimestamp(m.optString("FactoryTimestamp")) ?: return@mapNotNull null
                val value = m.optDouble("ValueInMgPerDl", Double.NaN).takeIf { !it.isNaN() } ?: return@mapNotNull null
                val direction = when (m.optInt("TrendArrow", 0)) {
                    1 -> "SingleDown"; 2 -> "FortyFiveDown"; 3 -> "Flat"; 4 -> "FortyFiveUp"; 5 -> "SingleUp"
                    else -> "NONE"
                }
                Reading(time, Math.round(value).toInt(), direction)
            }
        }

        // STRICT: "2/31/2026" is an error, not quietly Feb 28 (Java's default).
        private val LIBRE_TIME = DateTimeFormatter.ofPattern("M/d/uuuu h:mm:ss a", Locale.US)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT)

        /** FactoryTimestamp is UTC, "12/8/2026 3:04:05 PM". Null if unparseable (never "now"). */
        fun parseTimestamp(s: String): Long? = runCatching {
            LocalDateTime.parse(s.trim().uppercase(Locale.US), LIBRE_TIME).toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull()
    }
}

/** The configured source, or null when the watch isn't set up yet (or uses its own server). */
fun cgmSource(context: Context, s: WatchSettings): CgmSource? = when (s.source) {
    SourceKind.NIGHTSCOUT -> NightscoutSource(s.url, s.token)
    SourceKind.DEXCOM -> DexcomShareSource(s.username, s.password, s.region, SecureSessionStore(context))
    SourceKind.LIBRE -> LibreLinkUpSource(s.username, s.password, s.patientId, SecureSessionStore(context))
    SourceKind.SERVER, null -> null
}
