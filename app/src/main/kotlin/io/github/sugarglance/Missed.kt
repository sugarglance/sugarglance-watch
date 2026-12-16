package io.github.sugarglance

import android.content.Context
import android.provider.CallLog
import android.util.Log

/**
 * What he missed from PEOPLE, for the lit ring on the face and for what a tap
 * on the face opens.
 *
 * Missed call: read from the watch's own call history. A person counts as
 * missed if their most recent call is a missed one, newer than the last time
 * he opened the call picker for it from the face.
 *
 * Unread text: the watch keeps texts where no app can read them, so this is
 * our own log. The lock service notes the sender when a text pops up
 * (markText) and clears it when he opens that conversation or replies from
 * the pop-up (clearText). A text that arrives while the watch is off his
 * wrist, or while his phone is in use, doesn't pop up, so it isn't noted;
 * later texts in a conversation already marked don't need to be.
 */
object Missed {

    private const val PREFS = "missed"

    /** For the face: 0 nothing, 1 missed call, 2 unread text, 3 both. */
    fun state(context: Context): Int =
        (if (missedCall(context) != null) 1 else 0) + (if (unreadText(context) != null) 2 else 0)

    /** Who he most recently missed a call from, if anyone. */
    fun missedCall(context: Context): Person? {
        val latest = mutableMapOf<String, Pair<Int, Long>>() // label -> (type, date) of their latest call
        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                null,
                null,
                "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                var rows = 0
                while (c.moveToNext() && rows++ < 200) {
                    val person = personForNumber(c.getString(0)) ?: continue
                    if (person.label !in latest) latest[person.label] = c.getInt(1) to c.getLong(2)
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "missed: no call log permission")
            return null
        }
        val prefs = prefs(context)
        return latest
            .filter { (label, call) ->
                call.first == CallLog.Calls.MISSED_TYPE && call.second > prefs.getLong("callSeen:$label", 0)
            }
            .maxByOrNull { it.value.second }
            ?.let { personForLabel(it.key) }
    }

    /** Who most recently texted him without him opening the conversation yet. */
    fun unreadText(context: Context): Person? {
        val prefs = prefs(context)
        return PEOPLE
            .map { it to prefs.getLong("text:${it.label}", 0) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    fun markText(context: Context, person: Person) {
        val prefs = prefs(context)
        if (prefs.getLong("text:${person.label}", 0) > 0) return
        Log.i(TAG, "missed: unread text from ${person.label}")
        prefs.edit().putLong("text:${person.label}", System.currentTimeMillis()).apply()
        BgComplicationService.requestUpdateAll(context)
    }

    fun clearText(context: Context, person: Person) {
        val prefs = prefs(context)
        if (prefs.getLong("text:${person.label}", 0) == 0L) return
        Log.i(TAG, "missed: text from ${person.label} read")
        prefs.edit().remove("text:${person.label}").apply()
        BgComplicationService.requestUpdateAll(context)
    }

    /** He opened the call picker for this missed call: the ring stops lighting for it. */
    fun callSeen(context: Context, person: Person) {
        Log.i(TAG, "missed: call from ${person.label} seen")
        prefs(context).edit().putLong("callSeen:${person.label}", System.currentTimeMillis()).apply()
        BgComplicationService.requestUpdateAll(context)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
