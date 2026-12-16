package io.github.sugarglance.installer

import org.json.JSONArray
import org.json.JSONObject

enum class Source(val id: String, val label: String) {
    LIBRE("libre", "LibreLinkUp (FreeStyle Libre)"),
    DEXCOM("dexcom", "Dexcom Share"),
    NIGHTSCOUT("nightscout", "Nightscout"),
    SERVER("server", "My own server"),
}

data class PersonRow(val label: String = "", val number: String = "", val names: String = "") {
    val isBlank get() = label.isBlank() && number.isBlank() && names.isBlank()

    /** Contact names, comma separated in the form ("Mom, Mommy"). */
    val nameList get() = names.split(',').map(String::trim).filter(String::isNotEmpty)
}

enum class AlertStyle(val id: String, val short: String) {
    VIBRATE("vibrate", "Vibrate"),
    CHIME("chime", "Chime"),
    ALARM("alarm", "Alarm"),
}

/** One glucose alarm in the simple form: on/off, a threshold, a style. All day. */
data class AlarmRow(val on: Boolean, val value: String, val style: AlertStyle)

/** Placeholder the watch uses for a secret it already has (see SetupReceiver). */
const val KEEP = "(set)"

/**
 * Everything the parent fills in. [toSettingsJson] is what the watch's
 * SetupReceiver accepts; [problems] mirrors the watch's own checks, so most
 * mistakes are caught before anything is sent.
 */
data class Form(
    val source: Source = Source.LIBRE,
    val url: String = "",
    val token: String = "",
    val username: String = "",
    val password: String = "",
    val region: String = "us",
    val patientId: String = "",
    val people: List<PersonRow> = List(4) { PersonRow() },
    val pin: String = "",
    val pinAgain: String = "",
    val low: AlarmRow = AlarmRow(true, "70", AlertStyle.ALARM),
    val high: AlarmRow = AlarmRow(false, "250", AlertStyle.VIBRATE),
    val snoozeMinutes: String = "15",
    /** Reconfiguring a watch that already has settings: blank secrets mean "keep". */
    val existing: Boolean = false,
) {
    private val usesUrl get() = source == Source.NIGHTSCOUT || source == Source.SERVER
    private val usesLogin get() = source == Source.LIBRE || source == Source.DEXCOM

    /** Readable problems, empty when the form can be sent. */
    fun problems(): List<String> = buildList {
        if (usesUrl) {
            if (!url.trim().startsWith("https://")) add("The ${source.label} address must start with https://")
            if (source == Source.SERVER && token.isBlank() && !existing) add("Enter your server's watch token")
        }
        if (usesLogin) {
            if (username.isBlank()) add(if (source == Source.LIBRE) "Enter the LibreLinkUp email" else "Enter the Dexcom username")
            if (password.isBlank() && !existing) add("Enter the password")
        }
        val pinSet = pin.isNotEmpty() || !existing
        if (pinSet) {
            if (pin.length !in 4..8 || !pin.all(Char::isDigit)) add("The PIN must be 4 to 8 digits")
            else if (pin != pinAgain) add("The two PINs don't match")
        }
        val filled = people.filterNot { it.isBlank }
        if (filled.isEmpty()) add("Add at least one person the child can call and text")
        filled.forEach { p ->
            val who = p.label.ifBlank { "a person" }
            if (p.label.isBlank()) add("Every person needs a button label, like \"Mom\"")
            else if (p.label.trim().length > 10) add("\"${p.label}\" is too long for a button (10 characters max)")
            if (p.number.count(Char::isDigit) !in 7..15) add("Check the phone number for $who")
            if (p.nameList.isEmpty()) add("Enter how $who is saved in the child's contacts")
        }
        for ((name, a) in listOf("Low" to low, "High" to high)) {
            if (a.on && (a.value.toIntOrNull() ?: 0) !in 40..400) add("The $name alarm needs a value between 40 and 400")
        }
        if ((snoozeMinutes.toIntOrNull() ?: 0) !in 1..120) add("Snooze must be 1 to 120 minutes")
    }

    fun toSettingsJson(): JSONObject = JSONObject()
        .put("source", source.id)
        .put("url", if (usesUrl) url.trim().trimEnd('/') else "")
        .put("token", if (usesUrl) token.trim().ifEmpty { if (existing) KEEP else "" } else "")
        .put("username", if (usesLogin) username.trim() else "")
        .put("password", if (usesLogin) password.ifEmpty { if (existing) KEEP else "" } else "")
        .put("region", if (source == Source.DEXCOM) region else "us")
        .put("patientId", if (source == Source.LIBRE) patientId.trim() else "")
        .put("pin", pin.ifEmpty { if (existing) KEEP else "" })
        .put(
            "people",
            JSONArray().apply {
                people.filterNot { it.isBlank }.forEach {
                    put(
                        JSONObject().put("label", it.label.trim()).put("number", it.number.filter(Char::isDigit))
                            .put("names", JSONArray(it.nameList)),
                    )
                }
            },
        )
        .put(
            "rules",
            JSONObject().put("snoozeMinutes", snoozeMinutes.toInt()).put(
                "rules",
                JSONArray().apply {
                    for ((name, when_, a) in listOf(Triple("Low", "below", low), Triple("High", "above", high))) {
                        put(
                            JSONObject().put("name", name).put("enabled", a.on).put("from", "00:00").put("to", "23:59")
                                .put("when", when_).put("value", a.value.toIntOrNull() ?: 0).put("alert", a.style.id),
                        )
                    }
                },
            ),
        )

    companion object {
        /** Prefills the form from a watch's masked settings ("get"), for reconfiguring. */
        fun fromWatch(s: JSONObject): Form {
            val source = Source.entries.firstOrNull { it.id == s.optString("source") } ?: Source.LIBRE
            val people = s.optJSONArray("people")?.let { arr ->
                (0 until arr.length()).map { i ->
                    val p = arr.getJSONObject(i)
                    val names = p.optJSONArray("names")
                    PersonRow(
                        p.optString("label"),
                        p.optString("number"),
                        (0 until (names?.length() ?: 0)).joinToString(", ") { names!!.getString(it) },
                    )
                }
            } ?: emptyList()
            val rules = s.optJSONObject("rules")
            fun alarm(which: String, fallback: AlarmRow): AlarmRow {
                val arr = rules?.optJSONArray("rules") ?: return fallback
                val r = (0 until arr.length()).map(arr::getJSONObject).firstOrNull { it.optString("when") == which }
                    ?: return fallback.copy(on = false)
                return AlarmRow(
                    r.optBoolean("enabled", true),
                    r.optInt("value").toString(),
                    AlertStyle.entries.firstOrNull { it.id == r.optString("alert") } ?: AlertStyle.VIBRATE,
                )
            }
            val defaults = Form()
            return Form(
                source = source,
                url = s.optString("url"),
                token = "", // secrets come back masked; blank = keep
                username = s.optString("username"),
                password = "",
                region = s.optString("region", "us"),
                patientId = s.optString("patientId"),
                people = (people + List(4) { PersonRow() }).take(4),
                pin = "",
                pinAgain = "",
                low = alarm("below", defaults.low),
                high = alarm("above", defaults.high),
                snoozeMinutes = (rules?.optInt("snoozeMinutes", 15) ?: 15).toString(),
                existing = true,
            )
        }
    }
}
