package ke.co.banit.idle_detector_compose

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/*
 * Copyright 2025 Angatia Benson
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/** The part of an [IdleDetectorProvider]'s parameters that the detector needs, in one value. */
internal data class IdleSettings(
    val idleTimeout: Duration,
    val warningTimeout: Duration? = null,
    val checkInterval: Duration = 1.seconds,
    val detectInBackground: Boolean = true,
    val inputDebounce: Duration = 100.milliseconds,
)

/**
 * Passes each user interaction to every detector in the process.
 *
 * An app can have several providers, for example one per activity. A tap in one of them means that
 * the user is there, so it has to count for all of them. Main thread only.
 */
internal class InteractionHub {
    private val detectors = mutableListOf<IdleDetector>()

    /** When the user last did something under any detector, on the detectors' clock. */
    var lastInteraction = 0L

    fun add(detector: IdleDetector) {
        if (detector !in detectors) detectors += detector
    }

    fun remove(detector: IdleDetector) {
        detectors -= detector
    }

    fun onInteraction(at: Long) {
        lastInteraction = maxOf(lastInteraction, at)
        detectors.forEach { it.onInteraction(at) }
    }

    companion object {
        val Default = InteractionHub()
    }
}

/**
 * Tracks how long the user has been inactive and reports the warning and idle deadlines.
 *
 * Nothing polls. The detector sleeps until the next deadline, and wakes more often only while
 * something reads [timerState]. An interaction just moves the timestamp that the next wake-up
 * compares against.
 *
 * Time is measured with [SystemClock.elapsedRealtime], which includes deep sleep and doesn't move
 * when the user or the network changes the device's date and time. That is also why no background
 * work is needed: the time spent away is known exactly on return.
 *
 * Everything except [registerInteraction] and [onUserInput] must be called on the main thread.
 *
 * @param saved the result of an earlier [save], to carry on an existing session
 */
@Stable
internal class IdleDetector(
    settings: IdleSettings,
    private val onIdle: (IdleOrigin) -> Unit,
    private val onWarning: (Duration) -> Unit,
    saved: LongArray? = null,
    private val hub: InteractionHub = InteractionHub.Default,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    var settings = settings
        private set

    var lastInteraction = now()
        private set

    /** When the lifecycle was last paused, or null while it is resumed or was never paused. */
    private var pausedAt: Long? = null
    private var lastInput = Long.MIN_VALUE / 2
    private var isRunning = false
    private var isWarned = false
    private var lifecycle: Lifecycle? = null

    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { if (isRunning) evaluate(IdleOrigin.Foreground) }

    private val idleState = mutableStateOf(false)
    val isIdle: State<Boolean> get() = idleState

    /** Set by the first read of [timerState]. From then on the detector ticks. */
    @Volatile
    private var isCountdownRead = false

    /** Whether [publishedTimer] is being kept current by ticks. */
    private var isTicking = false
    private val publishedTimer = mutableStateOf(
        IdleTimerState.initial(settings.idleTimeout, settings.warningTimeout)
    )

    val timerState: State<IdleTimerState> = object : State<IdleTimerState> {
        override val value: IdleTimerState
            get() {
                // Read first, so that the reader is told about later changes in either case.
                val published = publishedTimer.value
                if (isTicking) return published
                if (!isCountdownRead) {
                    isCountdownRead = true
                    handler.post(tick)
                }
                return currentTimer()
            }
    }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> resume()
            Lifecycle.Event.ON_PAUSE -> pause()
            else -> Unit
        }
    }

    init {
        saved?.let(::restore)
    }

    fun attach(lifecycle: Lifecycle) {
        logDebug { "Attached with timeout ${settings.idleTimeout}, warning ${settings.warningTimeout}" }
        this.lifecycle = lifecycle
        hub.add(this)
        lifecycle.addObserver(lifecycleObserver)
    }

    fun detach() {
        logDebug { "Detached" }
        lifecycle?.removeObserver(lifecycleObserver)
        lifecycle = null
        hub.remove(this)
        stop()
    }

    /** Applies changed provider parameters to the running session without restarting it. */
    fun update(newSettings: IdleSettings) {
        if (newSettings == settings) return
        logDebug { "Settings changed to $newSettings" }
        settings = newSettings
        if (isRunning) evaluate(IdleOrigin.Foreground) else publishTimer()
    }

    /** Restarts the countdown for every detector. Safe to call from any thread. */
    fun registerInteraction() {
        val at = now()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            interactionAt(at)
        } else {
            handler.post { interactionAt(at) }
        }
    }

    /** Like [registerInteraction], but ignores input that follows other input too closely. */
    fun onUserInput() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(::onUserInput)
            return
        }
        val at = now()
        // Input that ends the idle state always counts.
        if (!idleState.value && at - lastInput < settings.inputDebounce.inWholeMilliseconds) return
        lastInput = at
        interactionAt(at)
    }

    private fun interactionAt(at: Long) {
        hub.onInteraction(at)
        // Not in the hub before the first composition is applied.
        if (lifecycle == null) onInteraction(at)
    }

    /** Called by the hub. Never invokes callbacks, so the hub can safely loop over detectors. */
    fun onInteraction(at: Long) {
        if (at < lastInteraction) return
        lastInteraction = at
        if (pausedAt != null) pausedAt = at

        val wasWarned = isWarned
        val wasIdle = idleState.value
        isWarned = false
        if (wasIdle) {
            logDebug { "Active again" }
            idleState.value = false
        }
        publishTimer()
        // Otherwise the pending wake-up is early now, which is harmless: it looks again and goes
        // back to sleep. That keeps scrolling cheap. After a warning it can be too late instead,
        // because it was meant for the idle deadline and the next warning may come before that.
        if (wasIdle || wasWarned || isTicking) scheduleNext()
    }

    private fun resume() {
        val pausedAt = pausedAt
        this.pausedAt = null
        isRunning = true
        if (pausedAt == null) {
            evaluate(IdleOrigin.Foreground)
            return
        }

        logDebug { "Resumed after ${now() - pausedAt} ms" }
        if (!settings.detectInBackground) {
            // Time away doesn't count, so carry on from where the countdown stopped.
            lastInteraction += now() - pausedAt
            evaluate(IdleOrigin.Foreground)
        } else {
            val wasIdleBefore = pausedAt - lastInteraction >= timeoutMillis
            evaluate(if (wasIdleBefore) IdleOrigin.Foreground else IdleOrigin.Background)
        }
    }

    private fun pause() {
        logDebug { "Paused" }
        pausedAt = now()
        stop()
    }

    private fun stop() {
        isRunning = false
        isTicking = false
        handler.removeCallbacks(tick)
    }

    /** Compares the time since the last interaction with the deadlines and reports what is new. */
    private fun evaluate(origin: IdleOrigin) {
        val elapsed = elapsedMillis()
        val isIdleNow = elapsed >= timeoutMillis
        val isWarningNow = !isIdleNow && warningAtMillis?.let { elapsed >= it } == true
        val reportIdle = isIdleNow && !idleState.value
        val reportWarning = isWarningNow && !isWarned

        // Finish all changes before calling out, because a callback may reset the detector.
        idleState.value = isIdleNow
        isWarned = isWarningNow
        isTicking = isCountdownRead
        publishTimer()
        scheduleNext()

        if (reportWarning) {
            val remaining = currentTimer().remainingTime
            logDebug { "Warning with $remaining left" }
            onWarning(remaining)
        }
        if (reportIdle) {
            logDebug { "Idle after $elapsed ms, origin $origin" }
            onIdle(origin)
        }
    }

    private fun scheduleNext() {
        handler.removeCallbacks(tick)
        if (!isRunning || idleState.value) return

        val elapsed = elapsedMillis()
        var delay = timeoutMillis - elapsed
        warningAtMillis?.let { if (elapsed < it) delay = minOf(delay, it - elapsed) }
        if (isTicking) delay = minOf(delay, tickMillis - elapsed % tickMillis)
        handler.postDelayed(tick, delay.coerceIn(1L, MAX_SLEEP_MILLIS))
    }

    private fun publishTimer() {
        publishedTimer.value = currentTimer()
    }

    private fun currentTimer(): IdleTimerState {
        val elapsed = elapsedMillis()
        // A wake-up arrives a few milliseconds late. Show the tick or warning mark it was meant
        // for, so that a countdown reads 0:59, 0:58, 0:57 and a warning gets its full time.
        val lastTick = elapsed - elapsed % tickMillis
        val lastMark = maxOf(lastTick, warningAtMillis?.takeIf { it <= elapsed } ?: 0L)
        val isLateWakeUp = elapsed < timeoutMillis && elapsed - lastMark <= WAKE_UP_TOLERANCE_MILLIS
        return IdleTimerState.fromElapsed(
            elapsedTime = (if (isLateWakeUp) lastMark else elapsed).milliseconds,
            timeout = settings.idleTimeout,
            warningThreshold = settings.warningTimeout,
        )
    }

    private fun elapsedMillis() = (now() - lastInteraction).coerceAtLeast(0L)

    private val timeoutMillis get() = settings.idleTimeout.inWholeMilliseconds

    private val warningAtMillis: Long?
        get() = settings.warningTimeout?.let { (timeoutMillis - it.inWholeMilliseconds).coerceAtLeast(0L) }

    private val tickMillis
        get() = settings.checkInterval.inWholeMilliseconds.coerceAtLeast(MIN_TICK_MILLIS)

    /** The session in a form that fits in saved instance state. */
    fun save(): LongArray = longArrayOf(
        PROCESS_ID,
        lastInteraction,
        pausedAt ?: now(),
        if (idleState.value) 1L else 0L,
        if (isWarned) 1L else 0L,
    )

    private fun restore(saved: LongArray) {
        val (processId, savedInteraction, savedPause, wasIdle, wasWarned) = saved
        // Another activity may have seen the user since this one was saved.
        lastInteraction = maxOf(savedInteraction, hub.lastInteraction)
        pausedAt = maxOf(savedPause, lastInteraction)

        // After process death the app has lost whatever it did in response to the callbacks, so
        // report again. After a rotation it hasn't, so don't.
        if (processId == PROCESS_ID && lastInteraction == savedInteraction) {
            idleState.value = wasIdle == 1L
            isWarned = wasWarned == 1L
        }
        publishTimer()
        logDebug { "Restored a session last active ${elapsedMillis()} ms ago" }
    }

    private companion object {
        /** Tells a new process from a recreated activity. */
        val PROCESS_ID = Random.nextLong()

        const val WAKE_UP_TOLERANCE_MILLIS = 50L
        const val MIN_TICK_MILLIS = 16L

        /** Keeps an infinite timeout from overflowing the handler's clock. */
        const val MAX_SLEEP_MILLIS = 60 * 60 * 1000L
    }
}
