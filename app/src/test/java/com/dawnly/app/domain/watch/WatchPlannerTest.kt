package com.dawnly.app.domain.watch

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchPlannerTest {
    private val alarm = Instant.parse("2026-11-02T05:30:00Z")
    private val hour = Duration.ofHours(1)

    private fun decide(now: String, alarmAt: Instant? = alarm, armedFor: Instant? = alarm) =
        WatchPlanner.decide(alarmAt, hour, Instant.parse(now), armedFor)

    @Test
    fun `no alarm is idle`() {
        assertEquals(WatchState.Idle, decide("2026-11-02T04:00:00Z", alarmAt = null))
    }

    @Test
    fun `the rescue watch keeps going just past the alarm`() {
        val startsAt = Instant.parse("2026-11-02T04:30:00Z")
        // At the alarm's time it may be ringing: still watching, never idle mid-ring.
        assertEquals(WatchState.Watching(alarm, startsAt), decide("2026-11-02T05:30:00Z"))
        assertEquals(WatchState.Watching(alarm, startsAt), decide("2026-11-02T05:34:00Z"))
        // Then it stops, rather than running on through the morning.
        assertEquals(WatchState.Idle, decide("2026-11-02T05:36:00Z"))
    }

    @Test
    fun `a snoozed alarm is not rescued as if the first one were ringing`() {
        // The 5:30 alarm was snoozed to 5:40: the 5:30 one is gone, so no rescue watch for it.
        val snoozed = alarm + Duration.ofMinutes(10)
        assertEquals(WatchState.Skipped(snoozed), decide("2026-11-02T05:31:00Z", alarmAt = snoozed, armedFor = alarm))
    }

    @Test
    fun `before the window it waits for the window start`() {
        val expected = WatchState.Waiting(alarm, Instant.parse("2026-11-02T04:30:00Z"))
        assertEquals(expected, decide("2026-11-01T23:00:00Z", armedFor = null))
        assertEquals(expected, decide("2026-11-02T04:29:59Z"))
    }

    @Test
    fun `armed alarm is watched from the window start`() {
        val expected = WatchState.Watching(alarm, Instant.parse("2026-11-02T04:30:00Z"))
        assertEquals(expected, decide("2026-11-02T04:30:00Z"))
        assertEquals(expected, decide("2026-11-02T05:29:00Z"))
    }

    @Test
    fun `alarm first seen inside its window is skipped`() {
        assertEquals(WatchState.Skipped(alarm), decide("2026-11-02T05:00:00Z", armedFor = null))
    }

    @Test
    fun `snoozed alarm is skipped even though an earlier alarm was armed`() {
        val snoozed = alarm + Duration.ofMinutes(10)
        assertEquals(
            WatchState.Skipped(snoozed),
            decide("2026-11-02T05:31:00Z", alarmAt = snoozed, armedFor = alarm),
        )
    }

    @Test
    fun `progress runs from 0 to 1 across the window`() {
        val watching = WatchState.Watching(alarm, Instant.parse("2026-11-02T04:30:00Z"))
        assertEquals(0f, watching.progress(Instant.parse("2026-11-02T04:00:00Z")))
        assertEquals(0.5f, watching.progress(Instant.parse("2026-11-02T05:00:00Z")))
        assertEquals(1f, watching.progress(Instant.parse("2026-11-02T06:00:00Z")))
    }

    @Test
    fun `custom windows are kept within bounds`() {
        assertEquals(WatchWindow.MIN, WatchWindow.clamp(Duration.ZERO))
        assertEquals(WatchWindow.MAX, WatchWindow.clamp(Duration.ofHours(8)))
        assertEquals(Duration.ofMinutes(45), WatchWindow.clamp(Duration.ofMinutes(45)))
    }

    @Test
    fun `a custom window is kept as picked from 5 minutes up to 3 hours and any minutes`() {
        assertEquals(Duration.ofMinutes(5), WatchWindow.clamp(Duration.ofMinutes(2)))
        assertEquals(Duration.ofMinutes(65), WatchWindow.clamp(Duration.ofMinutes(65)))
        assertEquals(Duration.ofMinutes(123), WatchWindow.clamp(Duration.ofMinutes(123)))
        assertEquals(Duration.ofMinutes(182), WatchWindow.clamp(Duration.ofMinutes(182)))
        assertEquals(Duration.ofMinutes(239), WatchWindow.clamp(Duration.ofHours(5)))
    }
}
