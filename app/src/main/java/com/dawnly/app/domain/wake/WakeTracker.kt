package com.dawnly.app.domain.wake

import java.time.Duration
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Turns raw phone events into [WakeSignals] for one watch window. Pure Kotlin, so it's easy to
 * test; `WakeWatcher` feeds it from Android.
 *
 * Times are milliseconds on a monotonic clock (`SystemClock.elapsedRealtime()`), so changing the
 * phone's clock can't add or remove screen time.
 *
 * Screen time only counts while the phone is unlocked: lighting up the lock screen to check the
 * time doesn't count.
 *
 * It also follows stretches of activity (screen in use, steps, movement, the charger, starting music), so the score
 * can tell activity that keeps going from one burst that stopped ([WakeSignals.keptGoing]).
 *
 * Not thread-safe; call it from one thread.
 *
 * @param resumeFrom readings saved before the process was killed, to carry on from. Everything
 *   adds on top of them; an open session, step baseline or stretch of activity isn't carried over.
 * @param ignoredApps apps whose opening doesn't count: launchers, the system UI, and Dawnly.
 */
class WakeTracker(
    resumeFrom: WakeSignals = WakeSignals(),
    private val ignoredApps: Set<String> = emptySet(),
) {
    private var closedScreenMillis = resumeFrom.screenOnTime.toMillis()
    private var inUseSince: Long? = null

    private var appsOpened = resumeFrom.appsOpened
    private var lastApp: String? = null

    private var touches = resumeFrom.touches
    private var lastTouchAt: Long? = null
    private var touchTimes: List<Long> = emptyList()
    private var playingSince: Long? = null

    private var closedSteps = resumeFrom.steps
    private var stepBaseline: Float? = null
    private var stepTotal: Float? = null

    private var movingSeconds = resumeFrom.movingTime.seconds
    private var gravity: Float? = null
    private var lastMovingSecond: Long? = null

    private var musicMillis = resumeFrom.musicTime.toMillis()
    private var lastMusicCheck: Long? = null
    private var musicPlaying = false
    // Music already on at the first check was put on to fall asleep to. After a restart with music
    // already counted, it's the user's own music carrying on.
    private var sleepMusic: Boolean? = if (musicMillis > 0) false else null
    private var silentSince: Long? = null

    private var chargerChanged = resumeFrom.chargerChanged

    private var stretchStart: Long? = null
    private var lastActive: Long? = null

    /** Whether apps opened can be counted (Usage access). Set by whoever reads usage events. */
    var appsAvailable: Boolean = resumeFrom.appsAvailable

    /** Whether steps can be counted right now. Set by whoever owns the step sensor. */
    var stepsAvailable: Boolean = resumeFrom.stepsAvailable

    /** Whether there's an accelerometer. */
    var movementAvailable: Boolean = resumeFrom.movementAvailable

    /** Whether touches can be counted (Usage access on Android 9+). */
    var touchesAvailable: Boolean = resumeFrom.touchesAvailable

    /** The phone is in use: unlocked, or the screen came on with no lock screen in the way. */
    fun onUnlocked(now: Long) {
        if (inUseSince != null) return
        markActive(now)
        inUseSince = now
    }

    fun onScreenOff(now: Long) {
        val since = inUseSince ?: return
        closedScreenMillis += (now - since).coerceAtLeast(0)
        inUseSince = null
        // In use the whole time, so the stretch ran on until now without a gap.
        lastActive = maxOf(lastActive ?: now, now)
    }

    /** The charger was plugged in or unplugged. */
    fun onChargerChanged(now: Long) {
        chargerChanged = true
        markActive(now)
    }

    /**
     * A touch on the screen. Unlike unlocking, it can't be done asleep, so it counts on its own
     * and as activity for the stretch.
     */
    fun onTouch(now: Long) {
        touches++
        lastTouchAt = now
        touchTimes = (touchTimes.filter { it >= now - TOUCH_TIMES_KEPT_MILLIS } + now)
        markActive(now)
    }

    /**
     * An app came to the front. Counts when it's a different app from the last one, so moving
     * between screens of one app doesn't count, but going back to it from the home screen does.
     */
    fun onAppResumed(packageName: String) {
        if (packageName == lastApp) return
        lastApp = packageName
        if (packageName !in ignoredApps) appsOpened++
    }

    /**
     * A reading from the step counter sensor: total steps since the phone booted. [now] is when it
     * arrived, for the stretch of activity; null leaves the stretch alone.
     */
    fun onStepCounter(totalSinceBoot: Float, now: Long? = null) {
        val baseline = stepBaseline
        // The counter resets on reboot; start a new baseline rather than go negative.
        if (baseline == null || totalSinceBoot < baseline) {
            foldSteps()
            stepBaseline = totalSinceBoot
        } else if (now != null && totalSinceBoot > (stepTotal ?: baseline)) {
            markActive(now)
        }
        stepTotal = totalSinceBoot
    }

    /**
     * The step sensor was unregistered. Keeps the steps so far, and the next reading starts a new
     * baseline, so steps taken while not counting are left out.
     */
    fun onStepCounterStopped() {
        foldSteps()
        stepBaseline = null
        stepTotal = null
    }

    /**
     * An accelerometer sample, in m/s², with the sensor's timestamp in nanoseconds. Gravity is
     * tracked as a slow average of the acceleration's size; a sample that strays from it by more
     * than [MOVING_THRESHOLD] is movement. A phone lying on a table or a pillow stays under it;
     * being picked up or carried goes over. Each second with movement counts once.
     *
     * [now] is when the sample arrived, for the stretch of activity (the sensor's own clock isn't
     * the same on every phone); null leaves the stretch alone.
     */
    fun onAcceleration(x: Float, y: Float, z: Float, timestampNanos: Long, now: Long? = null) {
        val size = sqrt(x * x + y * y + z * z)
        val g = gravity ?: size
        gravity = g + GRAVITY_SMOOTHING * (size - g)
        if (abs(size - g) <= MOVING_THRESHOLD) return
        val second = timestampNanos / 1_000_000_000L
        if (second != lastMovingSecond) {
            lastMovingSecond = second
            movingSeconds++
            if (now != null) markActive(now)
        }
    }

    /**
     * Whether media is playing, checked every few seconds. Only media the user started during the
     * window counts, and starting it is activity: media already playing at the first check is sleep
     * media, ignored until it has been off for [SLEEP_MEDIA_ENDED_MILLIS] (a pause between songs
     * doesn't end it). The time since the last check counts.
     */
    fun onMediaCheck(playing: Boolean, now: Long) {
        val last = lastMusicCheck
        lastMusicCheck = now
        if (playing && !musicPlaying) playingSince = now
        if (!playing) playingSince = null
        if (last == null) {
            if (sleepMusic == null) sleepMusic = playing
            musicPlaying = playing
            if (playing) playingSince = now
            return
        }
        // A video playing while the phone lies untouched is one someone fell asleep to, however
        // it got started; still being touched, it's someone awake watching it.
        if (playing && !touching(at = now)) sleepMusic = true
        if (!playing) {
            if (musicPlaying) silentSince = now
            musicPlaying = false
            val since = silentSince
            if (since != null && now - since >= SLEEP_MEDIA_ENDED_MILLIS) sleepMusic = false
            return
        }
        val started = !musicPlaying
        musicPlaying = true
        silentSince = null
        if (sleepMusic == true) return
        if (started) markActive(now)
        else musicMillis += (now - last).coerceIn(0, MAX_MUSIC_GAP_MILLIS)
    }

    fun signals(now: Long): WakeSignals {
        val openMillis = inUseSince?.let { (now - it).coerceAtLeast(0) } ?: 0
        return WakeSignals(
            screenOnTime = Duration.ofMillis(closedScreenMillis + openMillis),
            inUseFor = Duration.ofMillis(openMillis),
            sleepMediaPlaying = musicPlaying && (sleepMusic == true || !touching(at = now)),
            playingFor = Duration.ofMillis(playingSince?.let { (now - it).coerceAtLeast(0) } ?: 0),
            touchesWhilePlaying = touchesSince(playingSince ?: now),
            breathingTouches = awakeTouchCount(playingSince, now),
            appsOpened = appsOpened,
            appsAvailable = appsAvailable,
            steps = closedSteps + currentSteps(),
            stepsAvailable = stepsAvailable,
            movingTime = Duration.ofSeconds(movingSeconds),
            movementAvailable = movementAvailable,
            musicTime = Duration.ofMillis(musicMillis),
            chargerChanged = chargerChanged,
            touches = touches,
            touchesAvailable = touchesAvailable,
            lastTouchAgo = lastTouchAt?.let { Duration.ofMillis((now - it).coerceAtLeast(0)) },
            stretch = Duration.ofMillis(stretchMillis(now)),
            idle = latestActive(now)?.let { Duration.ofMillis((now - it).coerceAtLeast(0)) },
        )
    }

    /**
     * Taps in the minute before [at]: half a minute is what makes it "watching TV" rather than a
     * hand resting on the glass.
     */
    private fun touchesSince(at: Long): Int = touchTimes.count { it >= at - AWAKE_MEDIA_TOUCH_WINDOW }

    /** Touches spread over [playingFrom], the most there could be if someone tapped now and then. */
    private fun awakeTouchCount(playingFrom: Long?, now: Long): Int {
        val from = playingFrom ?: return 0
        return ((now - from) / AWAKE_MEDIA_TOUCH_WINDOW).toInt()
    }

    /** A tap within the last look at the screen: a sleeping hand's one-off tap doesn't last. */
    private fun touching(at: Long): Boolean =
        lastTouchAt?.let { at - it <= WakeSignals.TOUCH_RECENT.toMillis() } == true

    /** While the phone is in use, activity runs right up to [now]. */
    private fun latestActive(now: Long): Long? = if (inUseSince != null) now else lastActive

    private fun stretchMillis(now: Long): Long {
        val start = stretchStart ?: return 0
        val latest = latestActive(now) ?: return 0
        return (latest - start).coerceAtLeast(0)
    }

    /** Activity at [at]: carries the stretch on, or starts a new one after a quiet gap. */
    private fun markActive(at: Long) {
        val latest = latestActive(at)
        if (latest == null || at - latest >= WakeSignals.QUIET_GAP.toMillis()) stretchStart = at
        if (latest == null || at > latest) lastActive = at
    }

    private fun currentSteps(): Int {
        val baseline = stepBaseline ?: return 0
        val total = stepTotal ?: return 0
        return (total - baseline).toInt().coerceAtLeast(0)
    }

    private fun foldSteps() {
        closedSteps += currentSteps()
        stepBaseline = stepTotal
    }

    companion object {
        /** m/s² away from gravity. Hand tremor and a breathing sleeper stay well below it. */
        const val MOVING_THRESHOLD = 0.6f

        /** How fast the gravity estimate follows; at 5 samples a second, about 2 seconds. */
        private const val GRAVITY_SMOOTHING = 0.1f

        /** A missed check (the process slept) doesn't count as a long stretch of music. */
        private const val MAX_MUSIC_GAP_MILLIS = 15_000L

        /** As often as this, taps through playing media would mean someone awake. */
        private const val AWAKE_MEDIA_TOUCH_WINDOW = 60_000L

        /** Taps are kept as long as the longest of these needs. */
        private const val TOUCH_TIMES_KEPT_MILLIS = 10 * 60_000L

        /** Sleep media this long off has ended; media after that was started by someone awake. */
        const val SLEEP_MEDIA_ENDED_MILLIS = 30_000L
    }
}
