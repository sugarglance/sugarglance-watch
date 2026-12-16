package io.github.sugarglance

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.util.Log

/**
 * Glucose alarm on the watch, driven by the rules from /settings.
 *
 * Checked after every fetch. If a fresh reading matches a rule that's on and
 * active now, an alarm notification goes off full screen and repeats its
 * sound/vibration until tapped (FLAG_INSISTENT). Tapping snoozes for the
 * rules' snooze time; still matching after that, it goes off again. No rule
 * matching any more clears it. Closing it with Back silences it without a
 * snooze: it goes off again at the next check if still matching. Stale or
 * missing data never sets it off.
 *
 * Alert styles (one notification channel each, since a channel's sound is
 * fixed once created):
 *   alarm    alarm sound on the alarm volume + strong vibration; gets through Do Not Disturb
 *   chime    notification sound + vibration
 *   vibrate  vibration only
 */
object LowAlarm {

    private const val NOTIFICATION_ID = 70
    private const val PREFS = "low_alarm"
    private const val SNOOZED_UNTIL = "snoozed_until"

    /** Ringing stops by itself after this; the next check (≤5 min) sets it off again if still matching. */
    private const val RING_FOR_MS = 5 * 60_000L

    fun check(context: Context, result: BgResult) {
        val value = result.value
        if (result.status != "ok" || value <= 0) return // no current reading: say nothing, change nothing

        val rules = Rules.current(context)
        val rule = rules.match(value)
        if (rule == null) {
            if (isRinging(context)) Log.i(TAG, "alarm: cleared at $value")
            cancel(context)
            return
        }
        val snoozedUntil = prefs(context).getLong(SNOOZED_UNTIL, 0L)
        when {
            System.currentTimeMillis() < snoozedUntil -> Log.i(TAG, "alarm: ${rule.name} matches $value, snoozed")
            isRinging(context) -> Unit
            else -> ring(context, rule, result.big, rules.snoozeMinutes)
        }
    }

    fun ring(context: Context, rule: Rule, text: String, snoozeMinutes: Long) {
        val title = if (rule.below) "LOW" else "HIGH"
        Log.i(TAG, "alarm: RING $title $text rule=${rule.name} alert=${rule.alert}")
        val nm = context.getSystemService(NotificationManager::class.java)
        ensureChannels(nm)
        val screen = Intent(context, AlarmActivity::class.java)
            .putExtra(AlarmActivity.EXTRA_TITLE, title)
            .putExtra(AlarmActivity.EXTRA_TEXT, text)
            .putExtra(AlarmActivity.EXTRA_SNOOZE, snoozeMinutes)
            .putExtra(AlarmActivity.EXTRA_STYLE, rule.alert)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(
            context,
            0,
            screen,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, channelFor(rule.alert))
            .setSmallIcon(R.drawable.ic_bg)
            .setContentTitle("$title $text")
            .setContentText("Tap to snooze $snoozeMinutes min")
            .setOnlyAlertOnce(true) // the alarm screen does the ringing
            .setCategory(if (rule.alert == "alarm") Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
            .setOngoing(true)
            .setFullScreenIntent(open, true)
            .setContentIntent(open)
            .setTimeoutAfter(RING_FOR_MS)
            .build()
            .apply { flags = flags or Notification.FLAG_INSISTENT } // repeat until handled
        nm.notify(NOTIFICATION_ID, notification)

        // The alarm screen plays the sound and vibration itself. Open it
        // directly: Android shows a "full-screen" notification only in some
        // situations, and this watch doesn't reliably play notification
        // vibration. (Allowed from the background because LockService, an
        // accessibility service, runs in this app.)
        runCatching { context.startActivity(screen) }
            .onFailure { Log.w(TAG, "alarm: couldn't open the alarm screen: $it") }
    }

    fun snooze(context: Context, minutes: Long) {
        Log.i(TAG, "alarm: snoozed $minutes min")
        prefs(context).edit()
            .putLong(SNOOZED_UNTIL, System.currentTimeMillis() + minutes * 60_000)
            .apply()
        cancel(context)
    }

    /** The alarm screen closed (any way). Drop the notification so the alarm can go off again. */
    fun dismissed(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        AlarmActivity.current?.finish()
    }

    private fun isRinging(context: Context) =
        context.getSystemService(NotificationManager::class.java)
            .activeNotifications.any { it.id == NOTIFICATION_ID }

    private fun channelFor(alert: String) = when (alert) {
        "alarm" -> "bg_alarm"
        "chime" -> "bg_chime"
        else -> "bg_vibrate"
    }

    private fun ensureChannels(nm: NotificationManager) {
        nm.deleteNotificationChannel("low_alarm") // first version's single channel
        if (nm.getNotificationChannel("bg_alarm") == null) {
            nm.createNotificationChannel(
                NotificationChannel("bg_alarm", "Glucose alarm (loud)", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 800, 400, 800, 400, 800)
                    setBypassDnd(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }
        if (nm.getNotificationChannel("bg_chime") == null) {
            nm.createNotificationChannel(
                NotificationChannel("bg_chime", "Glucose alert (chime)", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 400, 2000)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }
        if (nm.getNotificationChannel("bg_vibrate") == null) {
            nm.createNotificationChannel(
                NotificationChannel("bg_vibrate", "Glucose alert (vibrate)", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 500, 1500) // a buzz every ~2 s until tapped
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
