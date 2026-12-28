package ke.co.banit.idle_detector_app

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ke.co.banit.idle_detector_app.ui.theme.IdleDetectorAppTheme
import ke.co.banit.idle_detector_compose.IdleDetectorConfig
import ke.co.banit.idle_detector_compose.IdleDetectorProvider
import ke.co.banit.idle_detector_compose.IdleOrigin
import kotlin.time.Duration.Companion.seconds

private const val TAG = "IdleDetectorDemo"

/** Short enough to try out by hand. Leave the app for 30 seconds to see [IdleOrigin.Background]. */
private val idleConfig = IdleDetectorConfig.builder()
    .timeout(30.seconds)
    .warningTimeout(10.seconds)
    .enableLogging()
    .build()

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            IdleDetectorProvider(
                config = idleConfig,
                onWarning = { remaining -> Log.d(TAG, "Session ends in $remaining") },
                onIdle = { origin ->
                    when (origin) {
                        IdleOrigin.Foreground -> Log.d(TAG, "Idle while the app was open")
                        IdleOrigin.Background -> Log.d(TAG, "Idle while the app was in the background")
                    }
                }
            ) {
                IdleDetectorAppTheme {
                    AppContent()
                }
            }
        }
    }
}
