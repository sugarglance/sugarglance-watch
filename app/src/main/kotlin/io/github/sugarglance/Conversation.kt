package io.github.sugarglance

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log

/**
 * Opens his Messages conversation with one person, history and all.
 *
 * Messages on the watch can only open a conversation by an internal id no
 * other app can see, so: open Messages on its conversation list, and the lock
 * service taps that person's conversation for him (see LockService). If there
 * is none (they've never texted), it falls back to the quick reply screen
 * addressed to them.
 */
object Conversation {

    @Volatile private var target: Person? = null
    @Volatile private var until = 0L

    /** The person whose conversation should be tapped open, while that's pending. */
    fun pending(): Person? = target?.takeIf { SystemClock.elapsedRealtime() < until }

    fun done() {
        target = null
    }

    fun open(context: Context, person: Person) {
        target = person
        until = SystemClock.elapsedRealtime() + 8_000
        val launch = context.packageManager.getLaunchIntentForPackage(MESSAGES_PACKAGE)
        if (launch == null) {
            done()
            reply(context, person)
            return
        }
        // Fresh task: Messages opens on its list, not whatever it last showed.
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    /** The watch's quick reply screen addressed to [person]: emoji, voice, keyboard, canned replies. */
    fun reply(context: Context, person: Person) {
        Log.i(TAG, "conversation: no conversation with ${person.label}, opening quick reply")
        context.startActivity(
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${person.number}"))
                .setPackage(MESSAGES_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }
}
