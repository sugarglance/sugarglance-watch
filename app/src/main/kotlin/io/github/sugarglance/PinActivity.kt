package io.github.sugarglance

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedDispatcher

/**
 * PIN pad shown over a locked app (or opened on purpose by long-pressing the
 * number on the BG screen). The right PIN unlocks everything for a few
 * minutes and reopens the app it covered. Four digits submit by themselves.
 * Back or 20 s without a tap goes to the watch face; so does screen-off (via
 * LockService). Three wrong tries lock the pad for 30 seconds.
 */
class PinActivity : Activity() {

    private val entered = StringBuilder()
    private var wrong = 0
    private var blockedUntil = 0L
    private lateinit var dots: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val idleClose = Runnable { goHome() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dots = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            text = "Enter PIN"
        }
        val pad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(dots, LinearLayout.LayoutParams(-2, dp(26)))
            listOf("123", "456", "789", "⌫0 ").forEach { row ->
                addView(
                    LinearLayout(this@PinActivity).apply {
                        gravity = Gravity.CENTER
                        row.forEach { addView(key(it)) }
                    },
                )
            }
        }
        setContentView(pad)
        visible = true // until finished: screen-off stops us before LockService hears of it
        handler.postDelayed(idleClose, IDLE_MS)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ) { goHome() }
        }
    }

    @Deprecated("Pre-API 33 back handling")
    override fun onBackPressed() = goHome()

    private fun key(c: Char) = TextView(this).apply {
        text = if (c == ' ') "" else c.toString()
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        if (c != ' ') {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2A2A2A"))
                cornerRadius = dp(18).toFloat()
            }
            setOnClickListener { press(c) }
        }
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(30)).apply { setMargins(dp(3), dp(2), dp(3), dp(2)) }
    }

    private fun press(c: Char) {
        handler.removeCallbacks(idleClose)
        handler.postDelayed(idleClose, IDLE_MS)
        val now = System.currentTimeMillis()
        if (now < blockedUntil) return
        if (c == '⌫') {
            if (entered.isNotEmpty()) entered.deleteCharAt(entered.length - 1)
        } else if (entered.length < PIN.length) {
            entered.append(c)
        }
        dots.text = if (entered.isEmpty()) "Enter PIN" else "●".repeat(entered.length)
        if (entered.length == PIN.length) check()
    }

    private fun check() {
        if (entered.toString() == PIN) {
            Log.i(TAG, "lock: unlocked for $UNLOCK_MINUTES min")
            LockState.unlock()
            // Reopen what was blocked (it was sent to the background).
            intent.getStringExtra(EXTRA_PACKAGE)
                ?.let { packageManager.getLaunchIntentForPackage(it) }
                ?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            finish()
            return
        }
        entered.clear()
        wrong++
        Log.i(TAG, "lock: wrong PIN ($wrong)")
        if (wrong >= 3) {
            wrong = 0
            blockedUntil = System.currentTimeMillis() + 30_000
            dots.text = "Wait 30s"
            handler.postDelayed({ dots.text = "Enter PIN" }, 30_000)
        } else {
            dots.text = "Wrong PIN"
        }
    }

    /** Back / idle: to the watch face, never to the locked app underneath. */
    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }


    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent) // latest covered app wins
    }

    override fun onDestroy() {
        visible = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PACKAGE = "covered_package"

        /** Read by LockService on screen-off. */
        @Volatile var visible = false
        private const val IDLE_MS = 20_000L
    }

    private fun dp(v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
