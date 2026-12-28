package ke.co.banit.idle_detector_compose

import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdleInteractionTest {

    private val view = View(ApplicationProvider.getApplicationContext())
    private var inputs = 0

    @Test
    fun `typing on an on-screen keyboard counts as input`() {
        val connection = connectionFromInterceptedRequest()

        connection.setComposingText("h", 1)
        connection.commitText("hello", 1)
        connection.deleteSurroundingText(1, 0)

        assertEquals(3, inputs)
        assertEquals("hell", connection.getTextBeforeCursor(10, 0).toString())
    }

    @Test
    fun `a keyboard that only reads the text does not count as input`() {
        val connection = connectionFromInterceptedRequest()

        connection.getTextBeforeCursor(10, 0)
        connection.beginBatchEdit()
        connection.endBatchEdit()
        connection.finishComposingText()

        assertEquals(0, inputs)
    }

    /** Sends a text field's request through the interceptor and connects to it as a keyboard would. */
    private fun connectionFromInterceptedRequest(): InputConnection {
        lateinit var intercepted: PlatformTextInputMethodRequest
        val fieldRequest = object : PlatformTextInputMethodRequest {
            override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
                BaseInputConnection(view, true)
        }
        val system = object : PlatformTextInputSession {
            override val view: View = this@IdleInteractionTest.view

            override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
                intercepted = request
                throw CancellationException("Session closed")
            }
        }

        runBlocking {
            try {
                IdleTextInputInterceptor { inputs++ }.interceptStartInputMethod(fieldRequest, system)
            } catch (_: CancellationException) {
                // The fake session ends as soon as it has the request.
            }
        }
        return intercepted.createInputConnection(EditorInfo())
    }
}
