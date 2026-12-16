package io.github.sugarglance

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.data.TimeRange
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * After this long without a successful refresh, the watch face stops showing
 * the value and shows "--" instead. The system asks for an update every 5 min;
 * this allows one missed update before the number disappears.
 */
private val VALID_FOR: Duration = Duration.ofMinutes(11)

class BgComplicationService : SuspendingComplicationDataSourceService() {

    override fun onComplicationActivated(complicationInstanceId: Int, type: ComplicationType) {
        UpdateWorker.schedule(this)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        if (type !in SUPPORTED) return null
        val now = Instant.now()
        val sample = BgResult("142→", Detail.Since("+3 · ^1 ago", now.minusSeconds(120)), "preview", now)
        return build(type, sample, tap = null)
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        if (request.complicationType !in SUPPORTED) return null
        val result = BgFetcher.fetch("complication")
        Rules.refresh(this)
        LowAlarm.check(this, result)
        return build(request.complicationType, result, tapIntent(), Missed.state(this))
    }

    private fun tapIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, FaceTapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        /** Ask the system to re-request every active instance of this complication. */
        fun requestUpdateAll(context: Context) {
            ComplicationDataSourceUpdateRequester.create(
                context,
                ComponentName(context, BgComplicationService::class.java),
            ).requestUpdateAll()
        }
    }
}

private val SUPPORTED = setOf(ComplicationType.RANGED_VALUE, ComplicationType.SHORT_TEXT)

/**
 * The face reads RANGED_VALUE as  reading + 1000 x missed:  the reading
 * (0-501, 0 = none) picks the number's color, and the thousands say what he
 * missed (Missed.state: 0 nothing, 1 call, 2 text, 3 both) for the lit ring.
 */
private const val MISSED_STEP = 1000
private const val MAX_VALUE = 4000f

/**
 * TEXT is the big line: a current reading or "--". TITLE is the small line:
 * "+4 · 3m ago", or why there's no number ("No reading 23m", "No connection").
 * Age counters keep ticking on the face between fetches.
 *
 * BG Face asks for RANGED_VALUE so it also gets the reading as a number (0 =
 * none) for coloring. It never draws a gauge. Other faces may ask for SHORT_TEXT.
 */
private fun build(type: ComplicationType, result: BgResult, tap: PendingIntent?, missed: Int = 0): ComplicationData {
    val text = PlainComplicationText.Builder(result.big).build()
    val description = PlainComplicationText.Builder(
        when (val d = result.detail) {
            is Detail.Fixed -> "Blood glucose ${result.big}. ${d.text}"
            is Detail.Since -> "Blood glucose ${result.big}"
        },
    ).build()
    val title: ComplicationText? = when (val d = result.detail) {
        is Detail.Fixed -> d.text.takeIf { it.isNotEmpty() }?.let { PlainComplicationText.Builder(it).build() }
        is Detail.Since -> TimeDifferenceComplicationText.Builder(
            TimeDifferenceStyle.SHORT_SINGLE_UNIT,
            // A reading stamped a little in the future (the CGM server's clock ahead
            // of the watch's) would read "Now ago": count from no later than the fetch.
            CountUpTimeReference(minOf(d.since, result.fetchedAt.minusSeconds(1))),
        )
            .setMinimumTimeUnit(TimeUnit.MINUTES)
            .setText(d.template)
            .build()
    }
    val validity = TimeRange.before(result.fetchedAt.plus(VALID_FOR))

    return if (type == ComplicationType.RANGED_VALUE) {
        RangedValueComplicationData.Builder(
            (result.value.coerceIn(0, MISSED_STEP - 1) + MISSED_STEP * missed).toFloat().coerceIn(0f, MAX_VALUE),
            0f,
            MAX_VALUE,
            description,
        )
            .setText(text)
            .setTitle(title)
            .setValidTimeRange(validity)
            .setTapAction(tap)
            .build()
    } else {
        ShortTextComplicationData.Builder(text, description)
            .setTitle(title)
            .setValidTimeRange(validity)
            .setTapAction(tap)
            .build()
    }
}
