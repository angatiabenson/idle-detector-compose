package ke.co.banit.idle_detector_compose

import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.Lifecycle.State.RESUMED
import androidx.lifecycle.Lifecycle.State.STARTED
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdleDetectorTest {

    private val hub = InteractionHub()

    private inner class Session(
        settings: IdleSettings,
        saved: LongArray? = null,
        onIdle: (IdleDetector) -> Unit = {},
    ) {
        val idleOrigins = mutableListOf<IdleOrigin>()
        val warnings = mutableListOf<Duration>()
        val owner = FakeLifecycleOwner()
        val detector: IdleDetector = IdleDetector(
            settings = settings,
            onIdle = {
                idleOrigins += it
                onIdle(detector)
            },
            onWarning = { warnings += it },
            saved = saved,
            hub = hub,
        )

        init {
            owner.moveTo(RESUMED)
            detector.attach(owner.lifecycle)
        }

        fun leaveApp() = owner.moveTo(STARTED)
        fun returnToApp() = owner.moveTo(RESUMED)

        /** Ends this session as Android does, and returns the state that Android keeps. */
        fun saveAndDestroy(): LongArray {
            leaveApp()
            val saved = detector.save()
            detector.detach()
            return saved
        }
    }

    private fun minuteSession(warning: Duration? = null) = Session(IdleSettings(1.minutes, warning))

    // region Foreground

    @Test
    fun `goes idle once, exactly at the timeout`() {
        val session = minuteSession()

        advance(1.minutes - 10.milliseconds)
        assertFalse(session.detector.isIdle.value)

        advance(10.milliseconds)
        assertTrue(session.detector.isIdle.value)
        assertEquals(listOf<IdleOrigin>(IdleOrigin.Foreground), session.idleOrigins)

        advance(1.hours)
        assertEquals(1, session.idleOrigins.size)
    }

    @Test
    fun `interaction restarts the countdown`() {
        val session = minuteSession()

        advance(50.seconds)
        session.detector.registerInteraction()
        advance(50.seconds)
        assertTrue(session.idleOrigins.isEmpty())

        advance(10.seconds)
        assertEquals(1, session.idleOrigins.size)
    }

    @Test
    fun `interaction after idle starts a new countdown`() {
        val session = minuteSession()

        advance(1.minutes)
        session.detector.registerInteraction()
        assertFalse(session.detector.isIdle.value)

        advance(1.minutes)
        assertEquals(2, session.idleOrigins.size)
    }

    @Test
    fun `a long check interval does not delay idle or warning`() {
        val session = Session(IdleSettings(1.minutes, 20.seconds, checkInterval = 45.seconds))

        advance(40.seconds)
        assertEquals(1, session.warnings.size)

        advance(20.seconds)
        assertEquals(1, session.idleOrigins.size)
    }

    @Test
    fun `resetting from inside the idle callback leaves the detector active`() {
        val session = Session(IdleSettings(1.minutes), onIdle = { it.registerInteraction() })

        advance(1.minutes)

        assertEquals(1, session.idleOrigins.size)
        assertFalse(session.detector.isIdle.value)

        advance(1.minutes)
        assertEquals(2, session.idleOrigins.size)
    }

    @Test
    fun `interaction can be registered from another thread`() {
        val session = minuteSession()

        advance(50.seconds)
        thread { session.detector.registerInteraction() }.join()
        advance(50.seconds)

        assertTrue(session.idleOrigins.isEmpty())
    }

    @Test
    fun `input within the debounce window is ignored unless the user was idle`() {
        val session = Session(IdleSettings(1.minutes, inputDebounce = 1.minutes))
        val detector = session.detector

        detector.onUserInput()
        val first = detector.lastInteraction
        advance(10.seconds)
        detector.onUserInput()
        assertEquals(first, detector.lastInteraction)

        advance(50.seconds)
        assertTrue(detector.isIdle.value)
        detector.onUserInput()
        assertFalse(detector.isIdle.value)
    }

    // endregion

    // region Warning

    @Test
    fun `warning fires once, on time, with the full warning time left`() {
        val session = minuteSession(warning = 20.seconds)

        advance(39.seconds)
        assertTrue(session.warnings.isEmpty())

        advance(20.seconds)
        assertEquals(listOf(20.seconds), session.warnings)
        assertTrue(session.idleOrigins.isEmpty())
    }

    @Test
    fun `warning fires again after an interaction`() {
        val session = minuteSession(warning = 20.seconds)

        advance(45.seconds)
        session.detector.registerInteraction()
        advance(45.seconds)

        assertEquals(2, session.warnings.size)
    }

    @Test
    fun `the next warning is on time when the warning period is longer than half the timeout`() {
        val session = minuteSession(warning = 50.seconds)

        advance(12.seconds)
        session.detector.registerInteraction()
        advance(10.seconds)

        assertEquals(listOf(50.seconds, 50.seconds), session.warnings)
    }

    @Test
    fun `returning after the timeout skips the warning`() {
        val session = minuteSession(warning = 20.seconds)

        session.leaveApp()
        advance(5.minutes)
        session.returnToApp()

        assertTrue(session.warnings.isEmpty())
        assertEquals(1, session.idleOrigins.size)
    }

    // endregion

    // region Background

    @Test
    fun `a timeout that passes in the background is reported as Background on return`() {
        val session = minuteSession()

        session.leaveApp()
        advance(5.minutes)
        assertTrue(session.idleOrigins.isEmpty())

        session.returnToApp()
        assertEquals(listOf<IdleOrigin>(IdleOrigin.Background), session.idleOrigins)
    }

    @Test
    fun `a short time away counts towards the timeout`() {
        val session = minuteSession()

        advance(20.seconds)
        session.leaveApp()
        advance(20.seconds)
        session.returnToApp()
        assertTrue(session.idleOrigins.isEmpty())

        advance(20.seconds)
        assertEquals(listOf<IdleOrigin>(IdleOrigin.Foreground), session.idleOrigins)
    }

    @Test
    fun `idle that was reported before leaving is not reported again`() {
        val session = minuteSession()

        advance(1.minutes)
        session.leaveApp()
        advance(5.minutes)
        session.returnToApp()

        assertEquals(listOf<IdleOrigin>(IdleOrigin.Foreground), session.idleOrigins)
    }

    @Test
    fun `without background detection the countdown stops while away`() {
        val session = Session(IdleSettings(1.minutes, detectInBackground = false))

        advance(20.seconds)
        session.leaveApp()
        advance(5.minutes)
        session.returnToApp()
        advance(39.seconds)
        assertTrue(session.idleOrigins.isEmpty())

        advance(1.seconds)
        assertEquals(listOf<IdleOrigin>(IdleOrigin.Foreground), session.idleOrigins)
    }

    // endregion

    // region Saved state

    @Test
    fun `a rotation does not restart the countdown`() {
        val before = minuteSession()
        advance(40.seconds)

        val after = Session(before.detector.settings, saved = before.saveAndDestroy())
        advance(20.seconds)

        assertTrue(before.idleOrigins.isEmpty())
        assertEquals(1, after.idleOrigins.size)
    }

    @Test
    fun `a rotation keeps the idle state without reporting it again`() {
        val before = minuteSession()
        advance(1.minutes)

        val after = Session(before.detector.settings, saved = before.saveAndDestroy())

        assertTrue(after.detector.isIdle.value)
        advance(5.minutes)
        assertTrue(after.idleOrigins.isEmpty())
    }

    @Test
    fun `idle is reported again to a new process`() {
        val before = minuteSession()
        advance(1.minutes)
        val saved = before.saveAndDestroy()
        saved[0]++ // The first entry identifies the process.

        val after = Session(before.detector.settings, saved = saved)

        assertEquals(1, after.idleOrigins.size)
    }

    @Test
    fun `a timeout that passes while the process is gone is reported as Background`() {
        val before = minuteSession()
        advance(10.seconds)
        val saved = before.saveAndDestroy()
        saved[0]++
        advance(5.minutes)

        val after = Session(before.detector.settings, saved = saved)

        assertEquals(listOf<IdleOrigin>(IdleOrigin.Background), after.idleOrigins)
    }

    // endregion

    // region Several providers

    @Test
    fun `interaction with one detector counts for all`() {
        val first = minuteSession()
        val second = minuteSession()

        advance(50.seconds)
        first.detector.registerInteraction()
        advance(50.seconds)

        assertTrue(first.idleOrigins.isEmpty())
        assertTrue(second.idleOrigins.isEmpty())
    }

    @Test
    fun `closing one screen does not stop detection in another`() {
        val first = minuteSession()
        val second = minuteSession()

        second.saveAndDestroy()
        advance(1.minutes)

        assertEquals(1, first.idleOrigins.size)
    }

    @Test
    fun `activity in a second screen keeps the first one alive`() {
        val first = minuteSession()
        first.leaveApp()
        val second = minuteSession()

        advance(50.seconds)
        second.detector.registerInteraction()
        advance(50.seconds)
        second.saveAndDestroy()
        first.returnToApp()

        assertTrue(first.idleOrigins.isEmpty())
    }

    // endregion

    // region Changing settings

    @Test
    fun `a changed timeout applies to the running countdown`() {
        val session = minuteSession()

        advance(30.seconds)
        session.detector.update(IdleSettings(2.minutes))
        advance(60.seconds)
        assertTrue(session.idleOrigins.isEmpty())

        session.detector.update(IdleSettings(80.seconds))
        assertEquals(1, session.idleOrigins.size)
    }

    @Test
    fun `an infinite timeout never goes idle`() {
        val session = Session(IdleSettings(Duration.INFINITE))

        advance(48.hours)

        assertTrue(session.idleOrigins.isEmpty())
        assertEquals(0f, session.detector.timerState.value.progress)
    }

    // endregion

    // region Countdown

    @Test
    fun `sleeps until the deadline while nothing reads the countdown`() {
        minuteSession()

        assertEquals(1.minutes, timeToNextWakeUp())
    }

    @Test
    fun `ticks at the check interval once something reads the countdown`() {
        val session = minuteSession()

        session.detector.timerState.value
        advance(1.milliseconds)

        assertTrue(timeToNextWakeUp() <= 1.seconds)
    }

    @Test
    fun `countdown shows every second exactly once`() {
        val session = Session(IdleSettings(5.seconds))
        session.detector.timerState.value

        val shown = List(6) {
            val text = session.detector.timerState.value.formattedRemainingTime
            advance(1.seconds)
            text
        }

        assertEquals(listOf("00:05", "00:04", "00:03", "00:02", "00:01", "00:00"), shown)
    }

    @Test
    fun `countdown ends idle when the timeout is not a multiple of the interval`() {
        val session = Session(IdleSettings(1.seconds, checkInterval = 333.milliseconds))
        session.detector.timerState.value

        advance(1.seconds)

        assertTrue(session.detector.timerState.value.isIdle)
        assertEquals(Duration.ZERO, session.detector.timerState.value.remainingTime)
    }

    private fun timeToNextWakeUp(): Duration {
        val next = shadowOf(Looper.getMainLooper()).nextScheduledTaskTime.toMillis()
        return (next - SystemClock.uptimeMillis()).milliseconds
    }

    // endregion
}
