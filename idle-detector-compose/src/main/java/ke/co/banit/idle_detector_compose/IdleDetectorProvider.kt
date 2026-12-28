package ke.co.banit.idle_detector_compose

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.time.Duration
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

/**
 * Composition local providing access to the idle state as a [State]<[Boolean]>.
 *
 * Consumers can collect this state to observe idle status changes in real-time.
 *
 * ## Usage
 * ```kotlin
 * val isIdle by LocalIdleDetectorState.current
 * if (isIdle) {
 *     ShowIdleOverlay()
 * }
 * ```
 *
 * @see LocalIdleReset
 * @see LocalIdleTimerState
 */
val LocalIdleDetectorState = compositionLocalOf<State<Boolean>> { mutableStateOf(false) }

/**
 * Composition local providing access to the timer state for countdown functionality.
 *
 * Provides real-time countdown information including remaining time, progress,
 * and warning period status.
 *
 * ## Usage
 * ```kotlin
 * val timerState by LocalIdleTimerState.current
 *
 * // Display remaining time
 * Text("Session expires in: ${timerState.formattedRemainingTime}")
 *
 * // Show progress bar
 * LinearProgressIndicator(progress = { timerState.progress })
 *
 * // Check warning state
 * if (timerState.isInWarningPeriod) {
 *     ShowWarningBanner()
 * }
 * ```
 *
 * @see IdleTimerState
 * @see LocalIdleDetectorState
 */
val LocalIdleTimerState = compositionLocalOf<State<IdleTimerState>> {
    mutableStateOf(IdleTimerState.initial(Duration.INFINITE))
}

/**
 * Composition local providing a function to manually reset the idle timer.
 *
 * Invoking this function marks the current time as the last interaction,
 * effectively resetting the idle timeout countdown. It can be called from any thread, for example
 * to keep the session alive while a video plays.
 *
 * ## Usage
 * ```kotlin
 * val resetIdle = LocalIdleReset.current
 * Button(onClick = resetIdle) {
 *     Text("I'm still here")
 * }
 * ```
 *
 * @throws IllegalStateException if accessed outside [IdleDetectorProvider] scope
 * @see LocalIdleDetectorState
 * @see LocalIdleTimerState
 */
val LocalIdleReset = compositionLocalOf<() -> Unit> {
    error("""
        IdleDetectorProvider not found in composition hierarchy.
        Ensure LocalIdleReset is accessed within IdleDetectorProvider's content.

        Example:
        IdleDetectorProvider(...) {
            YourApp() // Access LocalIdleReset here
        }
    """.trimIndent())
}

/**
 * Detects when the user has been inactive for [idleTimeout] anywhere inside [content].
 *
 * ## What counts as activity
 * Touch, mouse and hardware key input on [content], and text typed with an on-screen keyboard in any
 * Compose text field. Touches inside dialogs, popups and bottom sheets go to a window of their own;
 * add [resetIdleOnInteraction] to their content to count them. Call [LocalIdleReset] for activity
 * that the library can't see.
 *
 * All providers in the app share activity: input in one of them counts for the others.
 *
 * ## Lifecycle
 * The countdown carries on across rotation and other configuration changes, and across the system
 * killing the app in the background. If the timeout passes while the app is in the background, the
 * callback runs on return.
 *
 * Parameters can change at any time. The running countdown is measured against the new values.
 *
 * @param idleTimeout The duration after which the application is considered idle.
 * @param warningTimeout Optional duration before idle timeout to trigger warning callback.
 * @param checkInterval How often [LocalIdleTimerState] is updated while something reads it. It
 * doesn't affect the callbacks, which run on time.
 * @param onWarning Optional callback invoked when warning period begins, with remaining time until idle.
 * @param onIdleWithOrigin Callback invoked once when the application goes idle, with true if the
 * timeout passed while it was in the background.
 * @param content The content to be displayed within the idle detector context.
 */
@Composable
fun IdleDetectorProvider(
    idleTimeout: Duration,
    warningTimeout: Duration? = null,
    checkInterval: Duration = 1.seconds,
    onWarning: ((Duration) -> Unit)? = null,
    onIdleWithOrigin: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) = IdleDetectorHost(
    settings = IdleSettings(idleTimeout, warningTimeout, checkInterval),
    onWarning = onWarning,
    onIdle = { origin -> onIdleWithOrigin(origin.isBackground) },
    content = content,
)

@Composable
private fun IdleDetectorHost(
    settings: IdleSettings,
    onWarning: ((Duration) -> Unit)?,
    onIdle: (IdleOrigin) -> Unit,
    content: @Composable () -> Unit,
) {
    val currentOnWarning by rememberUpdatedState(onWarning)
    val currentOnIdle by rememberUpdatedState(onIdle)
    val activity = LocalContext.current.findActivity()

    fun createDetector(saved: LongArray?) = IdleDetector(
        settings = settings,
        onIdle = { origin -> currentOnIdle(origin) },
        onWarning = { remaining -> currentOnWarning?.invoke(remaining) },
        saved = saved,
    )

    val detector = rememberSaveable(
        saver = Saver<IdleDetector, LongArray>(
            // State is also saved when navigation takes this provider off screen. The user is
            // active then, so coming back has to start a new countdown instead of an expired one.
            save = { if (activity.isResumed()) null else it.save() },
            restore = { createDetector(it) },
        )
    ) { createDetector(saved = null) }

    SideEffect { detector.update(settings) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(detector, lifecycle) {
        detector.attach(lifecycle)
        onDispose { detector.detach() }
    }

    val resetIdle = remember(detector) { { detector.registerInteraction() } }
    val textInputInterceptor = remember(detector) { IdleTextInputInterceptor(detector::onUserInput) }

    CompositionLocalProvider(
        LocalIdleDetector provides detector,
        LocalIdleDetectorState provides detector.isIdle,
        LocalIdleTimerState provides detector.timerState,
        LocalIdleReset provides resetIdle,
    ) {
        InterceptPlatformTextInput(textInputInterceptor) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .resetIdleOnInteraction()
            ) {
                content()
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun Activity?.isResumed(): Boolean {
    val lifecycle = (this as? LifecycleOwner)?.lifecycle ?: return true
    return lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
}

/**
 * Kept for source compatibility. Use the overload whose `onIdle` receives an [IdleOrigin].
 *
 * @param idleTimeout The duration after which the application is considered idle.
 * @param checkInterval How often [LocalIdleTimerState] is updated while something reads it
 * @param onIdle Callback invoked when the application goes idle.
 * @param content The content to be displayed within the idle detector context.
 */
@Deprecated(
    message = "Use the overload whose onIdle receives an IdleOrigin",
    replaceWith = ReplaceWith(
        "IdleDetectorProvider(idleTimeout = idleTimeout, checkInterval = checkInterval, " +
            "onIdle = { _ -> onIdle() }, content = content)"
    )
)
@Composable
fun IdleDetectorProvider(
    idleTimeout: Duration,
    checkInterval: Duration = 1.seconds,
    onIdle: () -> Unit,
    content: @Composable () -> Unit,
) = IdleDetectorHost(
    settings = IdleSettings(idleTimeout, checkInterval = checkInterval),
    onWarning = null,
    onIdle = { onIdle() },
    content = content,
)

/**
 * A Composable function that provides idle detection with type-safe [IdleOrigin] callback.
 *
 * This overload uses [IdleOrigin] instead of a boolean flag for better type safety
 * and code clarity when handling idle state from different origins.
 *
 * ## Usage
 * ```kotlin
 * IdleDetectorProvider(
 *     idleTimeout = 5.minutes,
 *     onIdle = { origin ->
 *         when (origin) {
 *             IdleOrigin.Foreground -> showWarningDialog()
 *             IdleOrigin.Background -> logoutUser()
 *         }
 *     }
 * ) {
 *     YourApp()
 * }
 * ```
 *
 * @param idleTimeout Duration of inactivity before considered idle
 * @param checkInterval How often [LocalIdleTimerState] is updated while something reads it
 * @param onIdle Callback with type-safe [IdleOrigin] parameter
 * @param content The app content to wrap
 *
 * @see IdleOrigin
 * @see IdleDetectorConfig
 */
@Composable
@JvmName("IdleDetectorProviderWithIdleOrigin")
fun IdleDetectorProvider(
    idleTimeout: Duration,
    checkInterval: Duration = 1.seconds,
    onIdle: (IdleOrigin) -> Unit,
    content: @Composable () -> Unit,
) = IdleDetectorHost(
    settings = IdleSettings(idleTimeout, checkInterval = checkInterval),
    onWarning = null,
    onIdle = onIdle,
    content = content,
)

/**
 * A Composable function that provides idle detection using a configuration object.
 *
 * This overload accepts an [IdleDetectorConfig] for a more structured and
 * type-safe configuration approach, particularly useful when you need to
 * customize multiple parameters.
 *
 * ## Basic Usage
 * ```kotlin
 * val config = IdleDetectorConfig.Builder()
 *     .timeout(5.minutes)
 *     .checkInterval(2.seconds)
 *     .enableLogging()
 *     .build()
 *
 * IdleDetectorProvider(
 *     config = config,
 *     onIdle = { origin ->
 *         when (origin) {
 *             IdleOrigin.Foreground -> showWarning()
 *             IdleOrigin.Background -> logout()
 *         }
 *     }
 * ) {
 *     YourApp()
 * }
 * ```
 *
 * ## With Warning Timeout
 * ```kotlin
 * val config = IdleDetectorConfig.Builder()
 *     .timeout(5.minutes)
 *     .warningTimeout(1.minutes)  // Show warning 1 minute before idle
 *     .checkInterval(1.seconds)
 *     .enableLogging()
 *     .build()
 *
 * IdleDetectorProvider(
 *     config = config,
 *     onWarning = { remainingTime ->
 *         showToast("Session expires in ${remainingTime.inWholeSeconds}s")
 *     },
 *     onIdle = { origin -> logout() }
 * ) {
 *     YourApp()
 * }
 * ```
 *
 * @param config The idle detector configuration
 * @param onWarning Optional callback invoked when warning period begins, with remaining time until idle
 * @param onIdle Callback with type-safe [IdleOrigin] parameter
 * @param content The app content to wrap
 *
 * @see IdleDetectorConfig
 * @see IdleOrigin
 * @see LocalIdleTimerState
 */
@Composable
@JvmName("IdleDetectorProviderWithConfig")
fun IdleDetectorProvider(
    config: IdleDetectorConfig,
    onWarning: ((Duration) -> Unit)? = null,
    onIdle: (IdleOrigin) -> Unit,
    content: @Composable () -> Unit,
) {
    // Only ever switch logging on, so that this doesn't undo IdleDetectorLogger.isEnabled = true
    // elsewhere in the app.
    if (config.enableLogging) {
        SideEffect { IdleDetectorLogger.isEnabled = true }
    }

    IdleDetectorHost(
        settings = IdleSettings(
            idleTimeout = config.timeout,
            warningTimeout = config.warningTimeout,
            checkInterval = config.checkInterval,
            detectInBackground = config.enableBackgroundDetection,
            inputDebounce = if (config.debounceInteractions) config.interactionDebounceWindow else Duration.ZERO,
        ),
        onWarning = onWarning,
        onIdle = onIdle,
        content = content,
    )
}

/**
 * A Composable function that provides idle detection with warning support using type-safe callbacks.
 *
 * This overload provides the most comprehensive API with both warning and idle callbacks
 * using type-safe [IdleOrigin] for the idle callback.
 *
 * ## Usage
 * ```kotlin
 * IdleDetectorProvider(
 *     idleTimeout = 5.minutes,
 *     warningTimeout = 1.minutes,
 *     onWarning = { remainingTime ->
 *         showWarningDialog(remainingTime)
 *     },
 *     onIdle = { origin ->
 *         when (origin) {
 *             IdleOrigin.Foreground -> showIdleScreen()
 *             IdleOrigin.Background -> logoutUser()
 *         }
 *     }
 * ) {
 *     YourApp()
 * }
 * ```
 *
 * @param idleTimeout Duration of inactivity before considered idle
 * @param warningTimeout Duration before idle timeout to trigger warning (must be less than idleTimeout)
 * @param checkInterval How often [LocalIdleTimerState] is updated while something reads it
 * @param onWarning Callback invoked when warning period begins, with remaining time until idle
 * @param onIdle Callback with type-safe [IdleOrigin] parameter
 * @param content The app content to wrap
 *
 * @see IdleOrigin
 * @see LocalIdleTimerState
 */
@Composable
@JvmName("IdleDetectorProviderWithWarningAndIdleOrigin")
fun IdleDetectorProvider(
    idleTimeout: Duration,
    warningTimeout: Duration,
    checkInterval: Duration = 1.seconds,
    onWarning: (Duration) -> Unit,
    onIdle: (IdleOrigin) -> Unit,
    content: @Composable () -> Unit,
) = IdleDetectorHost(
    settings = IdleSettings(idleTimeout, warningTimeout, checkInterval),
    onWarning = onWarning,
    onIdle = onIdle,
    content = content,
)