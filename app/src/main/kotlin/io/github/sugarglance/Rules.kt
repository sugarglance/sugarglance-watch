package io.github.sugarglance

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalTime

/** One alarm rule, as edited on the worker's /settings page. */
data class Rule(
    val name: String,
    val enabled: Boolean,
    val from: LocalTime,
    val to: LocalTime,
    val below: Boolean, // false = above
    val value: Int,
    val alert: String, // alarm | chime | vibrate
) {
    /** Windows may wrap midnight: 20:00-07:00 covers the night. */
    fun activeAt(t: LocalTime): Boolean =
        if (from <= to) !t.isBefore(from) && t.isBefore(to) else !t.isBefore(from) || t.isBefore(to)

    fun matches(bg: Int, t: LocalTime): Boolean =
        enabled && activeAt(t) && (if (below) bg < value else bg > value)
}

data class RuleSet(val snoozeMinutes: Long, val rules: List<Rule>) {
    /** The first enabled rule that applies right now, or null. */
    fun match(bg: Int, t: LocalTime = LocalTime.now()): Rule? = rules.firstOrNull { it.matches(bg, t) }
}

/**
 * Keeps the rules. The last copy downloaded is saved on the watch, so alarms
 * keep working when it can't reach the worker. Until the first download, the
 * defaults below apply (same as the worker's defaults).
 */
object Rules {

    private const val PREFS = "rules"
    private const val JSON = "json"
    private const val FETCHED_AT = "fetched_at"
    private const val REFRESH_MS = 4 * 60_000L

    private val DEFAULT = """
        {"snoozeMinutes":15,"rules":[
          {"name":"Night","enabled":true,"from":"20:00","to":"07:00","when":"below","value":70,"alert":"alarm"},
          {"name":"Day","enabled":true,"from":"07:00","to":"20:00","when":"below","value":80,"alert":"vibrate"}]}
    """.trimIndent()

    /**
     * The rules in force. From the installer (kept in Settings), or for "your
     * own server" the last copy downloaded from it. Defaults until either exists.
     */
    fun current(context: Context): RuleSet {
        val s = Settings.current
        val json = if (s.source == SourceKind.SERVER) prefs(context).getString(JSON, null) else s.rulesJson
        return parse(json) ?: parse(DEFAULT)!!
    }

    /** "Your own server" only: downloads its rules if the saved copy is ~4 min old. Never throws. */
    suspend fun refresh(context: Context) {
        val s = Settings.current
        if (s.source != SourceKind.SERVER) return // rules come with the settings
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong(FETCHED_AT, 0L) < REFRESH_MS) return
        val body = withTimeoutOrNull(5_000) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val c = (URL("${s.url}/watch-rules").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5_000
                        readTimeout = 5_000
                        useCaches = false
                        setRequestProperty("Authorization", "Bearer ${s.token}")
                    }
                    try {
                        if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
                    } finally {
                        c.disconnect()
                    }
                }.getOrNull()
            }
        }
        val parsed = parse(body)
        if (parsed == null) {
            Log.i(TAG, "rules: refresh failed, keeping saved copy")
            return
        }
        p.edit().putString(JSON, body).putLong(FETCHED_AT, System.currentTimeMillis()).apply()
        Log.i(TAG, "rules: ${parsed.rules.count { it.enabled }} on, snooze ${parsed.snoozeMinutes}m")
    }

    /** Null if [json] isn't a valid rule set. */
    fun parse(json: String?): RuleSet? = runCatching {
        val o = JSONObject(json ?: return null)
        val arr = o.getJSONArray("rules")
        RuleSet(
            snoozeMinutes = o.getLong("snoozeMinutes").coerceIn(1, 120),
            rules = (0 until arr.length()).map { i ->
                val r = arr.getJSONObject(i)
                Rule(
                    name = r.optString("name", "Rule"),
                    enabled = r.optBoolean("enabled", true),
                    from = LocalTime.parse(r.getString("from")),
                    to = LocalTime.parse(r.getString("to")),
                    below = r.getString("when") != "above",
                    value = r.getInt("value"),
                    alert = r.getString("alert"),
                )
            },
        )
    }.getOrNull()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
