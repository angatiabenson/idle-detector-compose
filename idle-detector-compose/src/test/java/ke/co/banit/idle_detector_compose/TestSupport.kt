package ke.co.banit.idle_detector_compose

import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.robolectric.Shadows.shadowOf
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/** Moves the device clock forward and runs whatever becomes due on the main thread. */
internal fun advance(duration: Duration) {
    shadowOf(Looper.getMainLooper()).idleFor(duration.toJavaDuration())
}

internal class FakeLifecycleOwner : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    fun moveTo(state: Lifecycle.State) {
        registry.currentState = state
    }
}
