package io.github.sugarglance

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full screen "who?" for the Call and Text buttons: PEOPLE as big buttons in
 * a 2 x 2 grid, sized to stay inside the round screen. A tap calls, or opens
 * the conversation with that person, straight away. Opened from the lit face
 * for a missed call, the caller's button is outlined in white. Back returns
 * to the BG screen; 10 s untouched goes to the watch face.
 */
class PickActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    // Untouched: straight to the watch face (not back to the BG screen), so
    // the face is what shows when the screen dims a few seconds later.
    private val idleClose = Runnable {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val texting = intent.getStringExtra(EXTRA_MODE) == MODE_TEXT
        val highlight = intent.getStringExtra(EXTRA_HIGHLIGHT)
        val color = if (texting) "#43A047" else "#1E88E5"

        // Two rows of 52dp with a 6dp gap: 110dp tall, centered, so the outer
        // edges sit 55dp from the middle, where a 192dp round screen is still
        // 157dp wide. Two 74dp buttons and a 6dp gap (154dp) fit inside.
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        PEOPLE.chunked(2).forEachIndexed { r, row ->
            val line = LinearLayout(this).apply { gravity = Gravity.CENTER }
            row.forEachIndexed { c, person ->
                line.addView(
                    button(person, color, person.label == highlight) {
                        if (texting) text(person) else call(person)
                    },
                    LinearLayout.LayoutParams(dp(74f).toInt(), dp(52f).toInt()).apply {
                        if (c > 0) marginStart = dp(6f).toInt()
                    },
                )
            }
            grid.addView(
                line,
                LinearLayout.LayoutParams(-2, -2).apply { if (r > 0) topMargin = dp(6f).toInt() },
            )
        }
        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(grid, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            },
        )
        handler.postDelayed(idleClose, 10_000)
    }

    private fun button(person: Person, color: String, outlined: Boolean, onTap: () -> Unit) =
        TextView(this).apply {
            text = person.label
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = dp(18f)
                if (outlined) setStroke(dp(3f).toInt(), Color.WHITE)
            }
            setOnClickListener { onTap() }
        }

    private fun call(person: Person) {
        val canCall = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val action = if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        Log.i(TAG, "call button: ${person.label} action=${if (canCall) "CALL" else "DIAL"}")
        startActivity(Intent(action, Uri.parse("tel:${person.number}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun text(person: Person) {
        Log.i(TAG, "text button: ${person.label}")
        Conversation.open(this, person)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(idleClose)
        super.onDestroy()
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_HIGHLIGHT = "highlight"
        private const val MODE_CALL = "call"
        private const val MODE_TEXT = "text"

        fun open(context: Context, text: Boolean, highlight: Person? = null) = context.startActivity(
            Intent(context, PickActivity::class.java)
                .putExtra(EXTRA_MODE, if (text) MODE_TEXT else MODE_CALL)
                .putExtra(EXTRA_HIGHLIGHT, highlight?.label)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
