package io.github.sugarglance

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen glucose alarm ("LOW 65" / "HIGH 310"). One big button: snooze.
 *
 * Plays its own sound and vibration (like a clock alarm) rather than relying
 * on the notification's, which this watch doesn't reliably play:
 *   alarm    looping alarm sound on the alarm volume + strong repeating buzz
 *   chime    notification sound every few seconds + buzz
 *   vibrate  repeating buzz only
 * Stops on snooze, when LowAlarm clears it, or after 5 minutes (the next
 * check sets it off again if still matching and not snoozed).
 */
class AlarmActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private val vibrator by lazy { getSystemService(Vibrator::class.java) }
    private var style = "alarm"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val title = intent.getStringExtra(EXTRA_TITLE) ?: "LOW"
        val text = intent.getStringExtra(EXTRA_TEXT) ?: "--"
        val snooze = intent.getLongExtra(EXTRA_SNOOZE, 15L)
        style = intent.getStringExtra(EXTRA_STYLE) ?: "alarm"
        val red = Color.parseColor("#FF5252")
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.BLACK)
                addView(label(title, 22f, red))
                addView(label(text, 56f, red))
                addView(
                    label("Snooze $snooze min", 14f, Color.WHITE).apply {
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#C62828"))
                            cornerRadius = dp(19f)
                        }
                        layoutParams = LinearLayout.LayoutParams(dp(112f).toInt(), dp(38f).toInt()).apply {
                            topMargin = dp(10f).toInt()
                        }
                        setOnClickListener {
                            LowAlarm.snooze(this@AlarmActivity, snooze)
                            finish()
                        }
                    },
                )
            },
        )
        startEffects()
        handler.postDelayed({ finish() }, 5 * 60_000L)
    }

    private fun startEffects() {
        Log.i(TAG, "alarm: screen up, style=$style")
        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM) // alarm volume; plays in Do Not Disturb like a clock alarm
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        when (style) {
            "alarm" -> {
                buzz(longArrayOf(0, 800, 400, 800, 400, 800, 1200))
                ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                    ?.apply {
                        audioAttributes = alarmAttrs
                        isLooping = true
                        play()
                    }
            }
            "chime" -> {
                buzz(longArrayOf(0, 400, 3600))
                val chime = Runnable {
                    RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                        ?.apply { audioAttributes = alarmAttrs }
                        ?.also { ringtone = it }
                        ?.play()
                }
                fun loop() {
                    chime.run()
                    handler.postDelayed({ loop() }, 4_000)
                }
                loop()
            }
            else -> buzz(longArrayOf(0, 500, 1500)) // vibrate only: a buzz every ~2 s
        }
    }

    private fun buzz(pattern: LongArray) {
        vibrator?.vibrate(
            VibrationEffect.createWaveform(pattern, 0), // 0 = repeat from the start until cancelled
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
        )
    }

    private fun stopEffects() {
        handler.removeCallbacksAndMessages(null)
        ringtone?.stop()
        ringtone = null
        vibrator?.cancel()
    }

    override fun onDestroy() {
        stopEffects()
        if (current === this) current = null
        // Closed without Snooze (Back button, 5-min cap): clear the
        // notification too, so the next check (≤5 min) can go off again if
        // he's still low. Snooze is the only way to hold it off longer.
        LowAlarm.dismissed(this)
        super.onDestroy()
    }

    private fun label(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s
        textSize = size
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_SNOOZE = "snooze"
        const val EXTRA_STYLE = "style"

        /** The alarm on screen, so LowAlarm can close it when glucose recovers. */
        @Volatile var current: AlarmActivity? = null
    }
}
