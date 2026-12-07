package com.dawnly.app.domain.wake

import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeTrackerTest {
    private val second = 1_000L
    private val minute = 60 * second
    private val nanosPerSecond = 1_000_000_000L
    private val gravity = 9.81f

    @Test
    fun `starts with nothing`() {
        assertEquals(WakeSignals(), WakeTracker().signals(now = 0))
    }

    @Test
    fun `screen time runs from unlock until the screen goes off`() {
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 10 * second)
        assertEquals(Duration.ofSeconds(50), tracker.signals(now = minute).screenOnTime)

        tracker.onScreenOff(now = 2 * minute)
        assertEquals(Duration.ofSeconds(110), tracker.signals(now = 10 * minute).screenOnTime)
    }

    @Test
    fun `sessions add up`() {
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 0)
        tracker.onScreenOff(now = 2 * minute)
        tracker.onUnlocked(now = 10 * minute)
        tracker.onScreenOff(now = 13 * minute)
        assertEquals(Duration.ofMinutes(5), tracker.signals(now = 20 * minute).screenOnTime)
    }

    @Test
    fun `a second unlock event doesn't restart the session`() {
        // Screen on with no lock screen, then USER_PRESENT for the same session.
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 0)
        tracker.onUnlocked(now = 30 * second)
        assertEquals(Duration.ofMinutes(1), tracker.signals(now = minute).screenOnTime)
    }

    @Test
    fun `screen going off without an unlock adds nothing`() {
        // Lighting up the lock screen to check the time.
        val tracker = WakeTracker()
        tracker.onScreenOff(now = minute)
        assertEquals(Duration.ZERO, tracker.signals(now = 2 * minute).screenOnTime)
    }

    @Test
    fun `a clock running backwards never subtracts time`() {
        val tracker = WakeTracker()
        tracker.onUnlocked(now = minute)
        assertEquals(Duration.ZERO, tracker.signals(now = 0).screenOnTime)
        tracker.onScreenOff(now = 0)
        assertEquals(Duration.ZERO, tracker.signals(now = minute).screenOnTime)
    }

    @Test
    fun `a video left playing over a sleeping face is sleep media`() {
        // Started during the window, so it isn't sleep music by the old rule, but the screen is
        // never touched after it starts.
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 0)
        tracker.onMediaCheck(playing = false, now = 5 * second)
        tracker.onTouch(now = 8 * second)
        tracker.onMediaCheck(playing = true, now = 10 * second)
        assertFalse(tracker.signals(now = minute).sleepMediaPlaying)
        // No tap for a minute and a half: it's a screen nobody is using.
        assertTrue(tracker.signals(now = 4 * minute).sleepMediaPlaying)
        // Touched again, and it's someone watching.
        tracker.onTouch(now = 5 * minute)
        assertFalse(tracker.signals(now = 5 * minute).sleepMediaPlaying)
    }

    @Test
    fun `touches are counted and keep the activity going`() {
        val tracker = WakeTracker()
        tracker.onTouch(now = 0)
        tracker.onTouch(now = 10 * second)
        val signals = tracker.signals(now = 30 * second)
        assertEquals(2, signals.touches)
        assertEquals(Duration.ofSeconds(20), signals.lastTouchAgo)
        assertTrue(signals.touching)
        // A minute and a half after the last tap, the hand is no longer on the phone.
        assertFalse(tracker.signals(now = 2 * minute).touching)
    }

    @Test
    fun `touches counted before a restart carry on`() {
        val tracker = WakeTracker(resumeFrom = WakeSignals(touches = 3, touchesAvailable = true))
        tracker.onTouch(now = 0)
        assertEquals(4, tracker.signals(now = 0).touches)
        assertTrue(tracker.signals(now = 0).touchesAvailable)
    }

    @Test
    fun `the session in use is known and ends when the screen goes off`() {
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 0)
        assertEquals(Duration.ofMinutes(4), tracker.signals(now = 4 * minute).inUseFor)

        tracker.onScreenOff(now = 5 * minute)
        val after = tracker.signals(now = 6 * minute)
        assertEquals(Duration.ZERO, after.inUseFor)
        assertEquals(Duration.ofMinutes(5), after.screenOnTime)
    }

    @Test
    fun `a phone already in use when watching starts begins a session`() {
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 10 * second)
        tracker.onUnlocked(now = 20 * second) // the same session, not a new one
        assertEquals(Duration.ofSeconds(50), tracker.signals(now = minute).inUseFor)
    }

    @Test
    fun `sleep media playing is known from the music check`() {
        val tracker = WakeTracker()
        tracker.onMediaCheck(playing = true, now = 0)
        assertTrue(tracker.signals(now = 0).sleepMediaPlaying)

        tracker.onMediaCheck(playing = false, now = 5 * second)
        assertFalse(tracker.signals(now = 5 * second).sleepMediaPlaying)

        // Started once the sleep media has ended, and being touched: the user's own morning.
        tracker.onMediaCheck(playing = false, now = 40 * second)
        tracker.onTouch(now = 43 * second)
        tracker.onMediaCheck(playing = true, now = 45 * second)
        assertFalse(tracker.signals(now = 45 * second).sleepMediaPlaying)
    }

    @Test
    fun `opening different apps counts each one`() {
        val tracker = WakeTracker(ignoredApps = setOf("launcher"))
        tracker.onAppResumed("mail")
        tracker.onAppResumed("mail") // another screen of the same app
        tracker.onAppResumed("launcher")
        tracker.onAppResumed("news")
        tracker.onAppResumed("launcher")
        tracker.onAppResumed("mail") // back to it from the home screen
        assertEquals(3, tracker.signals(now = 0).appsOpened)
    }

    @Test
    fun `steps count from the first reading`() {
        val tracker = WakeTracker()
        tracker.onStepCounter(10_000f)
        assertEquals(0, tracker.signals(now = 0).steps)
        tracker.onStepCounter(10_042f)
        assertEquals(42, tracker.signals(now = 0).steps)
    }

    @Test
    fun `steps survive the counter resetting on reboot`() {
        val tracker = WakeTracker()
        tracker.onStepCounter(500f)
        tracker.onStepCounter(530f)
        tracker.onStepCounter(5f)
        tracker.onStepCounter(25f)
        assertEquals(50, tracker.signals(now = 0).steps)
    }

    @Test
    fun `steps taken while not counting are left out`() {
        val tracker = WakeTracker()
        tracker.onStepCounter(100f)
        tracker.onStepCounter(120f)
        tracker.onStepCounterStopped()
        assertEquals(20, tracker.signals(now = 0).steps)

        tracker.onStepCounter(300f)
        tracker.onStepCounter(310f)
        assertEquals(30, tracker.signals(now = 0).steps)
    }

    @Test
    fun `a phone lying still doesn't move`() {
        val tracker = WakeTracker()
        // Five samples a second for a minute, with a little sensor noise.
        for (i in 0 until 300) {
            val noise = if (i % 2 == 0) 0.05f else -0.05f
            tracker.onAcceleration(0.1f, 0.2f, gravity + noise, i * nanosPerSecond / 5)
        }
        assertEquals(Duration.ZERO, tracker.signals(now = 0).movingTime)
    }

    @Test
    fun `each second with movement counts once`() {
        val tracker = WakeTracker()
        tracker.onAcceleration(0f, 0f, gravity, 0)
        // Swinging while carried: 10 seconds from second 100, 5 samples a second.
        for (i in 0 until 50) {
            val swing = if (i % 2 == 0) 3f else -3f
            tracker.onAcceleration(swing, 0f, gravity + swing, 100 * nanosPerSecond + i * nanosPerSecond / 5)
        }
        assertEquals(Duration.ofSeconds(10), tracker.signals(now = 0).movingTime)
    }

    @Test
    fun `music time adds up between checks, not across long gaps`() {
        val tracker = WakeTracker()
        tracker.onMediaCheck(playing = false, now = 0)
        tracker.onTouch(now = 4 * second) // started by hand, not fallen asleep to
        tracker.onMediaCheck(playing = true, now = 5 * second)
        tracker.onTouch(now = 12 * second)
        tracker.onMediaCheck(playing = true, now = 10 * second)
        tracker.onTouch(now = 13 * second)
        tracker.onMediaCheck(playing = true, now = 20 * second) // 11s
        tracker.onTouch(now = 21 * second)
        tracker.onMediaCheck(playing = true, now = 30 * second) // 10s
        // The process slept for 10 minutes: only a short stretch counts.
        tracker.onMediaCheck(playing = true, now = 15 * second + 10 * minute)
        assertEquals(Duration.ofSeconds(25), tracker.signals(now = 0).musicTime)
    }

    @Test
    fun `music already playing when watching starts is sleep music and doesn't count`() {
        val tracker = WakeTracker()
        for (i in 0..12) tracker.onMediaCheck(playing = true, now = i * 5 * second)
        val signals = tracker.signals(now = minute)
        assertEquals(Duration.ZERO, signals.musicTime)
        assertEquals(null, signals.idle)
    }

    @Test
    fun `a short pause in sleep music is still sleep music`() {
        // The next track loading.
        val tracker = WakeTracker()
        tracker.onMediaCheck(playing = true, now = 0)
        tracker.onMediaCheck(playing = false, now = 5 * second)
        tracker.onMediaCheck(playing = true, now = 15 * second)
        tracker.onMediaCheck(playing = true, now = 20 * second)
        assertEquals(Duration.ZERO, tracker.signals(now = 20 * second).musicTime)
    }

    @Test
    fun `music started after sleep music ended counts and is activity`() {
        val tracker = WakeTracker()
        tracker.onMediaCheck(playing = true, now = 0)
        tracker.onMediaCheck(playing = false, now = 5 * second)
        tracker.onMediaCheck(playing = false, now = 40 * second)
        tracker.onTouch(now = 43 * second) // picked up and started by hand
        tracker.onMediaCheck(playing = true, now = 45 * second)
        tracker.onMediaCheck(playing = true, now = 50 * second)
        val signals = tracker.signals(now = 50 * second)
        assertEquals(Duration.ofSeconds(5), signals.musicTime)
        assertEquals(Duration.ofSeconds(5), signals.idle)
    }

    @Test
    fun `music that already counted keeps counting after a restart`() {
        val tracker = WakeTracker(resumeFrom = WakeSignals(musicTime = Duration.ofSeconds(90)))
        tracker.onMediaCheck(playing = true, now = 0)
        tracker.onTouch(now = 1 * second) // still being used, so it's not sleep media
        tracker.onMediaCheck(playing = true, now = 5 * second)
        assertEquals(Duration.ofSeconds(95), tracker.signals(now = 5 * second).musicTime)
    }

    @Test
    fun `resumes from saved readings`() {
        val saved = WakeSignals(
            screenOnTime = Duration.ofMinutes(3),
            appsOpened = 2,
            steps = 12,
            stepsAvailable = false,
            movingTime = Duration.ofSeconds(40),
            musicTime = Duration.ofSeconds(90),
        )
        val tracker = WakeTracker(resumeFrom = saved)
        assertEquals(saved, tracker.signals(now = 0))

        tracker.onUnlocked(now = 0)
        tracker.onAppResumed("mail")
        tracker.onStepCounter(1_000f)
        tracker.onStepCounter(1_008f)
        val signals = tracker.signals(now = minute)
        assertEquals(Duration.ofMinutes(4), signals.screenOnTime)
        assertEquals(3, signals.appsOpened)
        assertEquals(20, signals.steps)
    }

    @Test
    fun `a quick time check at night doesn't count as awake`() {
        val settings = WakeSignalSettings()
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 0)
        tracker.onScreenOff(now = 20 * second)
        assertFalse(WakeScore.of(tracker.signals(now = 30 * minute), settings).isAwake)

        tracker.onUnlocked(now = 30 * minute)
        tracker.onChargerChanged(now = 31 * minute)
        assertTrue(WakeScore.of(tracker.signals(now = 35 * minute), settings).isAwake)
    }

    @Test
    fun `screen use is one stretch of activity that keeps going`() {
        val tracker = WakeTracker()
        tracker.onUnlocked(now = 0)
        val inUse = tracker.signals(now = 4 * minute)
        assertEquals(Duration.ofMinutes(4), inUse.stretch)
        assertEquals(Duration.ZERO, inUse.idle)
        assertTrue(inUse.keptGoing)

        tracker.onScreenOff(now = 5 * minute)
        val after = tracker.signals(now = 7 * minute)
        assertEquals(Duration.ofMinutes(5), after.stretch)
        assertEquals(Duration.ofMinutes(2), after.idle)
        assertFalse(after.keptGoing)
    }

    @Test
    fun `a burst that stopped doesn't keep going, and activity after a quiet gap starts again`() {
        val tracker = WakeTracker()
        // Up for a minute, walking: 60 steps.
        tracker.onStepCounter(1_000f, now = 0)
        tracker.onStepCounter(1_030f, now = 30 * second)
        tracker.onStepCounter(1_060f, now = minute)
        assertEquals(Duration.ofSeconds(30), tracker.signals(now = minute).stretch)
        assertFalse(tracker.signals(now = minute).keptGoing)

        // Back to bed; rolling over 20 minutes later starts a new stretch.
        tracker.onAcceleration(0f, 0f, gravity, 0, now = 2 * minute)
        tracker.onAcceleration(0f, 0f, gravity + 5f, nanosPerSecond, now = 21 * minute)
        val rolled = tracker.signals(now = 21 * minute)
        assertEquals(Duration.ZERO, rolled.stretch)
        assertFalse(rolled.keptGoing)
    }

    @Test
    fun `activity with short pauses is one stretch`() {
        val tracker = WakeTracker()
        tracker.onStepCounter(1_000f, now = 0)
        tracker.onStepCounter(1_010f, now = minute)
        tracker.onStepCounter(1_020f, now = 3 * minute)
        tracker.onStepCounter(1_030f, now = 4 * minute)
        val signals = tracker.signals(now = 4 * minute + 30 * second)
        // From the first steps counted (a minute in) to the latest.
        assertEquals(Duration.ofMinutes(3), signals.stretch)
        assertTrue(signals.keptGoing)
    }

    @Test
    fun `a charger change is seen and is activity`() {
        val tracker = WakeTracker()
        tracker.onChargerChanged(now = minute)
        val signals = tracker.signals(now = minute)
        assertTrue(signals.chargerChanged)
        assertEquals(Duration.ZERO, signals.idle)
        assertTrue(WakeTracker(resumeFrom = signals).signals(now = 0).chargerChanged)
    }
}
