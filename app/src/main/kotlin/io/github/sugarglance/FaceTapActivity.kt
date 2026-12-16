package io.github.sugarglance

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * A tap on the face. Something missed (the ring is lit): open it. A missed
 * call opens the Call picker with the caller outlined; an unread text opens
 * that conversation. Otherwise the BG screen, as always. No screen of its own.
 */
class FaceTapActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bgScreen = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val call = Missed.missedCall(this)
        val text = if (call == null) Missed.unreadText(this) else null
        when {
            call != null -> {
                Log.i(TAG, "face tap: missed call from ${call.label}")
                Missed.callSeen(this, call)
                startActivity(bgScreen) // Back from the picker lands on the BG screen
                PickActivity.open(this, text = false, highlight = call)
            }
            text != null -> {
                Log.i(TAG, "face tap: unread text from ${text.label}")
                Conversation.open(this, text) // the lock clears it once the conversation shows
            }
            else -> startActivity(bgScreen)
        }
        finish()
    }
}
