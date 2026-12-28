package ke.co.banit.idle_detector_compose

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdleDetectorComponentsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var idleCount = 0

    private fun setContent(content: @Composable () -> Unit) {
        composeRule.setContent {
            IdleDetectorProvider(
                idleTimeout = 1.minutes,
                warningTimeout = 20.seconds,
                onWarning = {},
                onIdle = { _ -> idleCount++ },
                content = content,
            )
        }
        composeRule.waitForIdle()
    }

    private fun wait(duration: Duration) {
        advance(duration)
        composeRule.waitForIdle()
    }

    /** Lets the UI react between finger down and finger up, as it does for a real tap. */
    private fun slowTap(text: String) {
        composeRule.onNodeWithText(text).performTouchInput { down(center) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text).performTouchInput { up() }
        composeRule.waitForIdle()
    }

    @Test
    fun `tapping the banner button calls onDismiss and hides the banner`() {
        var dismissed = 0
        setContent { IdleBanner(onDismiss = { dismissed++ }) }
        wait(1.minutes)

        slowTap("I'm here")

        assertEquals(1, dismissed)
        composeRule.onNodeWithText("I'm here").assertDoesNotExist()
    }

    @Test
    fun `tapping the inline warning button calls onAction`() {
        var actions = 0
        setContent { IdleWarningInline { actions++ } }
        wait(1.minutes)

        slowTap("Keep Active")

        assertEquals(1, actions)
    }

    @Test
    fun `the dialog can be shown for the warning period`() {
        var extended = 0
        setContent {
            IdleWarningDialog(
                onExtendSession = { extended++ },
                onLogout = {},
                visible = LocalIdleTimerState.current.value.isInWarningPeriod,
            )
        }
        composeRule.onNodeWithText("Stay Logged In").assertDoesNotExist()

        wait(45.seconds)
        composeRule.onNodeWithText("Stay Logged In").assertIsDisplayed().performClick()
        wait(30.seconds)

        assertEquals(1, extended)
        assertEquals(0, idleCount)
        composeRule.onNodeWithText("Stay Logged In").assertDoesNotExist()
    }

    @Test
    fun `touches in a dialog count when its content has the modifier`() {
        setContent {
            Dialog(onDismissRequest = {}) {
                Box(Modifier.resetIdleOnInteraction().size(100.dp).testTag("dialog")) { Text("Pay") }
            }
        }

        wait(50.seconds)
        composeRule.onNodeWithTag("dialog").performClick()
        wait(50.seconds)

        assertEquals(0, idleCount)
    }
}
