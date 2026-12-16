package io.github.sugarglance

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Opened by tapping the face: the current value, why/how old, when it was
 * fetched, and a Call pill that opens into Mom / Dad.
 */
class MainActivity : Activity() {

    private val scope = MainScope()
    private lateinit var value: TextView
    private lateinit var fetched: TextView
    private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        value = TextView(this).apply {
            textSize = 52f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            text = "…"
        }
        fetched = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.BLACK)
                addView(value)
                addView(fetched)
                addView(callRow)
            },
        )
        showCallPill()
        UpdateWorker.schedule(this)

        // Parent's way in: long-press the number for the PIN pad, then
        // everything (Settings, Wireless debugging...) is open for a few
        // minutes. Works even if the lock ever misbehaves around Settings.
        value.setOnLongClickListener {
            startActivity(Intent(this, PinActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }

        // Test hooks for adb. This is the launcher activity, so other apps could
        // send these too; they only show screens, nothing is dialed or sent.
        //   adb shell am start -n io.github.sugarglance/.MainActivity --es test_alarm 65 --es test_style vibrate
        intent.getStringExtra("test_alarm")?.let { text ->
            val style = intent.getStringExtra("test_style") ?: "alarm"
            val rule = Rule("Test", true, java.time.LocalTime.MIN, java.time.LocalTime.MAX, true, 999, style)
            LowAlarm.ring(this, rule, text, Rules.current(this).snoozeMinutes)
        }
        // Same, for the pickers (screenshots, emulator tests). Only opens a
        // picker; nothing is dialed or sent without a tap.
        //   adb shell am start -n io.github.sugarglance/.MainActivity --es test_pick call --es test_highlight Mom
        intent.getStringExtra("test_pick")?.let { mode ->
            val highlight = intent.getStringExtra("test_highlight")?.let { h -> PEOPLE.firstOrNull { it.label == h } }
            PickActivity.open(this, text = mode == "text", highlight = highlight)
        }

        // Ask once so the buttons dial immediately. If refused, they still work
        // but open the dialer with the number filled in (one more tap).
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 1)
        }
    }

    // Two small pills under the number. Each opens a full screen picker:
    // PEOPLE as big buttons (PickActivity).
    private val callRow by lazy {
        LinearLayout(this).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10f).toInt() }
        }
    }

    private fun showCallPill() {
        callRow.removeAllViews()
        callRow.addView(pill("Call") { PickActivity.open(this, text = false) })
        callRow.addView(pill("Text") { PickActivity.open(this, text = true) })
    }

    private fun pill(label: String, onTap: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#2A2A2A"))
            cornerRadius = dp(15f)
        }
        layoutParams = LinearLayout.LayoutParams(dp(52f).toInt(), dp(30f).toInt()).apply {
            marginStart = dp(4f).toInt()
            marginEnd = dp(4f).toInt()
        }
        setOnClickListener { onTap() }
    }

    override fun onResume() {
        super.onResume()
        scope.launch {
            val result = BgFetcher.fetch("activity")
            Rules.refresh(this@MainActivity)
            LowAlarm.check(this@MainActivity, result)
            value.text = result.big
            value.setTextColor(colorFor(result.value))
            val why = when (val d = result.detail) {
                is Detail.Fixed -> d.text
                is Detail.Since -> d.template.replace(
                    "^1",
                    "${Duration.between(d.since, result.fetchedAt).toMinutes().coerceAtLeast(0)}m",
                )
            }
            fetched.text = listOf(why, "fetched ${clock.format(result.fetchedAt)}")
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            BgComplicationService.requestUpdateAll(this@MainActivity) // bring the face up to date too
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

/** Same ranges and colors as BG Face (watchface.xml). 0 = no current reading. */
private fun colorFor(value: Int): Int = Color.parseColor(
    when {
        value <= 0 -> "#FFFFFF"
        value < 80 -> "#FF5252"
        value <= 180 -> "#69F0AE"
        value <= 260 -> "#FFD740"
        else -> "#FF9100"
    },
)
