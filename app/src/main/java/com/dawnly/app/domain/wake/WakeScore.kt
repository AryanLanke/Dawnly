package com.dawnly.app.domain.wake

import com.dawnly.app.domain.learn.SignShares
import com.dawnly.app.domain.learn.SignWeights
import java.time.Duration

/**
 * How close the user is to counting as awake, sign by sign. Each progress value runs from 0 to 1
 * (1 = that sign's goal reached), and is null when the sign doesn't count: switched off in
 * settings, or not available on this phone (steps, apps opened, movement).
 *
 * The progress of the counted signs adds up, and the user counts as awake once it reaches 1 and
 * [needed] different kinds of sign have shown (phone use, steps, movement, music, the charger), at
 * least one of them phone use, steps or movement. So 5 minutes on the phone alone isn't enough by
 * default, but 3 minutes on it and a walk to the kitchen is. A quick time check adds only a sliver.
 *
 * Music and the charger never count alone. Sleep music is left out before it gets here
 * ([WakeTracker]), so only music started during the window counts.
 *
 * The activity also has to be still going and have lasted a few minutes ([keptGoing], from
 * [WakeSignals.keptGoing]), so one burst that stopped doesn't count.
 *
 * Phone use can be enough on its own, in two ways. A whole screen goal's worth in one
 * uninterrupted session ([longPhoneSession]) counts at once, because the screen could not have
 * timed out without being touched. Twice the goal, added up across sessions ([screenAlone]), counts
 * too: the screen locking between apps is not falling asleep, and someone lying down with a phone
 * has no other kind of sign to show. Both meet the total and the kinds asked for, however little
 * learning has come to trust screen time: what they rest on is the screen staying lit, not the
 * weight. Media playing only argues for sleep while the screen isn't being touched
 * ([touched]); see the veto below.
 */
data class WakeScore(
    val screenTime: Float?,
    val phoneUse: Float?,
    val steps: Float?,
    val movement: Float?,
    val music: Float?,
    val charger: Float? = null,
    val keptGoing: Boolean = true,
    /**
     * The phone has been in use for the whole screen goal in one uninterrupted session, and no
     * sleep media is playing. That is strong enough on its own: see the class comment.
     */
    val longPhoneSession: Boolean = false,
    /**
     * The screen has been on long enough to stand on its own: twice the screen goal, and never
     * less than [SCREEN_ALONE_MIN]. It doesn't need one unbroken session, so a glance at the
     * notifications between apps doesn't reset it, and it doesn't need a second kind of sign,
     * which someone lying down with a phone can't produce.
     */
    val screenAlone: Boolean = false,
    /**
     * The screen has been tapped, typed on or swiped on during the window, so media playing is
     * something being watched or read along with, not a video left running over a sleeping face.
     */
    val touched: Boolean = false,
    /**
     * Media playing while the screen is touched now and then: someone watching, not a hand that
     * fell asleep on the glass. See [WakeSignals.awakeMedia].
     */
    val handsOff: Boolean = false,
    /** How many different kinds of sign have to show, out of those that can count. */
    val needed: Int = 1,
) {
    /** The sum of the counted signs' progress, as learning weighs them. */
    val total: Float get() = listOfNotNull(screenTime, phoneUse, steps, movement, music, charger).sum()

    /** Each sign's part, for learning which signs show on the user's real mornings. */
    val shares: SignShares get() = SignShares(screenTime, phoneUse, steps, movement)

    /**
     * How close to awake, from 0 to 1. A long uninterrupted session meets the bar by itself, even
     * when learning counts screen time for less.
     */
    val value: Float get() = if (longPhoneSession) 1f else total.coerceIn(0f, 1f)

    /** Screen time and apps opened are one kind: both are using the phone. */
    private val phone: Float?
        get() = if (screenTime == null && phoneUse == null) null else maxOf(screenTime ?: 0f, phoneUse ?: 0f)

    private val mainKinds: List<Float?> get() = listOf(phone, steps, movement)

    private val allKinds: List<Float?> get() = mainKinds + listOf(music, charger)

    /** How many kinds of sign have shown clearly (at least [SHOWN] of the way to their goal). */
    val kindsShown: Int get() = allKinds.count { it.shown() }

    /** The kinds that have to show: [needed], but never more than can count here. */
    val kindsNeeded: Int get() = needed.coerceIn(1, allKinds.count { it != null }.coerceAtLeast(1))

    /** Like [kindsNeeded], but media being touched on counts as a kind of its own. */
    private val kindsNeededHere: Int
        get() = needed.coerceIn(1, allKinds.count { it != null }.coerceAtLeast(1) + if (touched) 1 else 0)

    /** What each way of counting the whole total can be read as, side by side. */
    val paths: String
        get() = "long=$longPhoneSession alone=$screenAlone taps=$handsOff " +
            "kinds=$kindsShown/$kindsNeededHere total=$total"

    /** Never true when no sign counts: then Dawnly has nothing to go on. */
    val isAwake: Boolean
        get() = keptGoing &&
            mainKinds.any { it.shown() } &&
            (longPhoneSession || screenAlone ||
                (handsOff && kindsShown >= kindsNeededHere) ||
                (total >= 1f - EPSILON && kindsShown >= kindsNeeded))

    private fun Float?.shown() = this != null && this >= SHOWN - EPSILON

    companion object {
        /** So 0.6 + 0.4 counts as 1 despite float rounding. */
        private const val EPSILON = 1e-4f

        /** What a charger change adds: a strong sign, but not enough alone. */
        const val CHARGER_SHARE = 0.4f

        /** A sign has shown once it's this far to its goal: a glance at the clock isn't one. */
        const val SHOWN = 0.3f

        /** The least screen time that counts on its own, however low the screen goal is set. */
        val SCREEN_ALONE_MIN: Duration = Duration.ofMinutes(6)

        /** How long music has to play to count fully. */
        private const val MUSIC_GOAL_MILLIS = 60_000L

        /**
         * [weights] is how much each sign is trusted, learned from the user's answers
         * (`Learning`); evenly by default. A trusted sign's progress counts for a little more.
         */
        fun of(signals: WakeSignals, settings: WakeSignalSettings, weights: SignWeights = SignWeights.Even): WakeScore {
            val handsOff = awakeMedia(signals)
            return WakeScore(
            screenTime = settings.useScreenTime.then {
                weights.screen * progress(signals.screenOnTime.toMillis(), settings.screenTimeGoal.toMillis())
            },
            phoneUse = (settings.usePhoneUse && signals.appsAvailable).then {
                weights.apps * progress(signals.appsOpened.toLong(), settings.appsOpenedGoal.toLong())
            },
            steps = (settings.useSteps && signals.stepsAvailable).then {
                weights.steps * progress(signals.steps.toLong(), settings.stepsGoal.toLong())
            },
            movement = (settings.useMovement && signals.movementAvailable).then {
                weights.movement * progress(signals.movingTime.toMillis(), settings.movementGoal.toMillis())
            },
            music = settings.useMusic.then { progress(signals.musicTime.toMillis(), MUSIC_GOAL_MILLIS) },
            charger = settings.useCharger.then { if (signals.chargerChanged) CHARGER_SHARE else 0f },
            keptGoing = signals.keptGoing,
            screenAlone = settings.useScreenTime &&
                settings.screenTimeGoal > Duration.ZERO &&
                signals.screenOnTime >= screenAloneGoal(settings) &&
                !sleepVeto(signals),
            // The screen can't time out while it's being touched, so a lit session this long with
            // taps over it is someone awake: sleep media can't argue with that.
            longPhoneSession = settings.useScreenTime &&
                settings.screenTimeGoal > Duration.ZERO &&
                signals.inUseFor >= settings.screenTimeGoal &&
                (!sleepVeto(signals) || handsOff),
            touched = handsOff,
            handsOff = handsOff,
            needed = settings.signsNeeded,
        )
        }

        /**
         * Media playing only argues for sleep while nothing is being touched: a video with taps
         * over it is someone awake watching it, and that used to switch off the only sign that
         * works lying down.
         */
        private fun sleepVeto(signals: WakeSignals): Boolean =
            signals.sleepMediaPlaying && !signals.touched

        /** Media playing, and the screen touched now and then through it. */
        private fun awakeMedia(signals: WakeSignals): Boolean =
            signals.awakeMedia

        /** Twice the screen goal, so a longer look than the goal itself, and at least the floor. */
        private fun screenAloneGoal(settings: WakeSignalSettings): Duration =
            maxOf(settings.screenTimeGoal.multipliedBy(2), SCREEN_ALONE_MIN)

        private inline fun Boolean.then(value: () -> Float): Float? = if (this) value() else null

        private fun progress(value: Long, goal: Long): Float =
            if (goal <= 0) 1f else (value.toFloat() / goal).coerceIn(0f, 1f)
    }
}
