package ke.co.banit.idle_detector_compose

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Runs the provider in a real activity, through the lifecycle that Android puts it through. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdleDetectorProviderTest {

    class TestActivity : ComponentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContent { content() }
        }

        companion object {
            var content: @Composable () -> Unit = {}
        }
    }

    private val origins = mutableListOf<IdleOrigin>()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // The clock starts again in each test, but the process stays.
        InteractionHub.Default.lastInteraction = 0L
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, TestActivity::class.java))
    }

    @After
    fun tearDown() {
        TestActivity.content = {}
        IdleDetectorLogger.isEnabled = false
    }

    private fun launch(
        savedState: Bundle? = null,
        content: @Composable () -> Unit,
    ): ActivityController<TestActivity> {
        TestActivity.content = content
        val controller = Robolectric.buildActivity(TestActivity::class.java)
        if (savedState == null) controller.setup() else controller.setup(savedState)
        advance(1.seconds)
        return controller
    }

    @Composable
    private fun MinuteProvider(content: @Composable () -> Unit = {}) {
        IdleDetectorProvider(
            idleTimeout = 1.minutes,
            onIdle = { origin -> origins += origin },
            content = content,
        )
    }

    @Test
    fun `calls the latest callback, not the first one`() {
        var user by mutableStateOf("nobody")
        val loggedOut = mutableListOf<String>()
        launch {
            val current = user
            IdleDetectorProvider(
                idleTimeout = 1.minutes,
                onIdle = { _ -> loggedOut += current },
            ) {}
        }

        user = "Wanjiru"
        advance(1.minutes)

        assertEquals(listOf("Wanjiru"), loggedOut)
    }

    @Test
    fun `applies a changed timeout`() {
        var timeout by mutableStateOf(1.minutes)
        launch {
            IdleDetectorProvider(idleTimeout = timeout, onIdle = { origin -> origins += origin }) {}
        }

        timeout = 10.minutes
        advance(5.minutes)
        assertTrue(origins.isEmpty())

        advance(5.minutes)
        assertEquals(1, origins.size)
    }

    @Test
    fun `recreating the activity does not restart the countdown`() {
        val controller = launch { MinuteProvider() }

        advance(40.seconds)
        controller.recreate()
        advance(25.seconds)

        assertEquals(1, origins.size)
    }

    @Test
    fun `reports a timeout that passed while Android had destroyed the activity`() {
        // The same lambda both times, because Compose ties saved state to the place in the code.
        val content = @Composable { MinuteProvider() }
        val before = launch(content = content)
        val savedState = Bundle()
        before.pause().stop().saveInstanceState(savedState).destroy()
        advance(5.minutes)

        launch(savedState, content)

        assertEquals(listOf<IdleOrigin>(IdleOrigin.Background), origins)
    }

    @Test
    fun `navigating back to a screen starts a new countdown`() {
        var isOnScreen by mutableStateOf(true)
        launch {
            val screens = rememberSaveableStateHolder()
            if (isOnScreen) screens.SaveableStateProvider("account") { MinuteProvider() }
        }

        isOnScreen = false
        advance(5.minutes)
        isOnScreen = true
        advance(30.seconds)

        assertTrue(origins.isEmpty())
    }

    @Test
    fun `touching the content restarts the countdown`() {
        val controller = launch { MinuteProvider() }

        advance(50.seconds)
        controller.tapCentre()
        advance(50.seconds)

        assertTrue(origins.isEmpty())
    }

    @Test
    fun `background detection can be switched off`() {
        val config = IdleDetectorConfig.builder().timeout(1.minutes).disableBackgroundDetection().build()
        val controller = launch {
            IdleDetectorProvider(config = config, onIdle = { origin -> origins += origin }) {}
        }

        controller.pause()
        advance(5.minutes)
        controller.resume()
        advance(10.seconds)

        assertTrue(origins.isEmpty())
    }

    @Test
    fun `a config without logging leaves logging as it is`() {
        IdleDetectorLogger.isEnabled = true
        val config = IdleDetectorConfig(timeout = 1.minutes)

        launch { IdleDetectorProvider(config = config, onIdle = { _ -> }) {} }

        assertTrue(IdleDetectorLogger.isEnabled)
    }

    @Test
    fun `provides the same state objects when it recomposes`() {
        var recompositions by mutableStateOf(0)
        val idleStates = mutableSetOf<State<Boolean>>()
        val timerStates = mutableSetOf<State<IdleTimerState>>()
        launch {
            val count = recompositions
            MinuteProvider {
                count.toString()
                idleStates += LocalIdleDetectorState.current
                timerStates += LocalIdleTimerState.current
            }
        }

        recompositions++
        advance(1.seconds)

        assertEquals(1, idleStates.size)
        assertEquals(1, timerStates.size)
    }

    private fun ActivityController<TestActivity>.tapCentre() {
        val window = get().window.decorView
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, window.width / 2f, window.height / 2f, 0)
            window.dispatchTouchEvent(event)
            event.recycle()
        }
    }
}
