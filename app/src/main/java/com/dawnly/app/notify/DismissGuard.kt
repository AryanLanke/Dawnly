package com.dawnly.app.notify

import com.dawnly.app.domain.watch.WatchWindow
import java.time.Duration
import java.time.Instant

/** Whether a dismiss request would hit the alarm the prompt is about. */
enum class DismissCheck {
    /** The prompt's alarm is still the next one, and still ahead. */
    Ok,

    /**
     * The alarm's time has just come and the Clock app still lists this very alarm as the next
     * one: it is ringing now, so dismissing it can't hit anything else. See [checkRinging].
     */
    Ringing,

    /** The prompt's alarm time has come; it's ringing, snoozed, or done. */
    AlarmPassed,

    /** No alarm is set any more, so the prompt's alarm is already off. */
    AlarmGone,

    /** Another alarm is next now, e.g. the prompt's alarm was dismissed and tomorrow's is next. */
    AlarmChanged,
}

/**
 * Guards against dismissing the wrong alarm. `ACTION_DISMISS_ALARM` with search mode "next"
 * dismisses whatever alarm is next *when the request arrives*, so a stale prompt about today's
 * alarm would skip tomorrow's. Only [DismissCheck.Ok] and [DismissCheck.Ringing] may send the
 * request.
 */
object DismissGuard {
    /**
     * Like [check], but for the few minutes after the alarm, while it is still ringing. That is
     * only safe when the Clock app still lists this alarm: sending "dismiss the next alarm" then
     * turns off the one that's ringing, not tomorrow's. When the Clock app has already moved on,
     * it stays [DismissCheck.AlarmPassed] and nothing is sent.
     */
    fun checkRinging(
        promptAlarmAt: Instant?,
        nextAlarmAt: Instant?,
        now: Instant,
        rescue: Duration = WatchWindow.RESCUE,
    ): DismissCheck = when {
        promptAlarmAt == null -> DismissCheck.AlarmChanged
        now.isBefore(promptAlarmAt) -> check(promptAlarmAt, nextAlarmAt, now)
        now.isBefore(promptAlarmAt.plus(rescue)) && (nextAlarmAt == null || nextAlarmAt == promptAlarmAt) ->
            DismissCheck.Ringing
        else -> DismissCheck.AlarmPassed
    }

    fun check(promptAlarmAt: Instant?, nextAlarmAt: Instant?, now: Instant): DismissCheck = when {
        promptAlarmAt == null -> DismissCheck.AlarmChanged
        !now.isBefore(promptAlarmAt) -> DismissCheck.AlarmPassed
        nextAlarmAt == null -> DismissCheck.AlarmGone
        nextAlarmAt != promptAlarmAt -> DismissCheck.AlarmChanged
        else -> DismissCheck.Ok
    }
}
