# Changelog

## 0.3.0 (unreleased)

### Fixed

- A timeout that passed while the phone was asleep was often reported as `IdleOrigin.Foreground`
  instead of `Background`, so apps that log out only on `Background` didn't.
- Changing the device's date or time could end a session at once or keep it open.
- Rotating the phone restarted the countdown and cleared the idle state.
- An app that Android had killed in the background came back with a fresh session.
- With a provider in more than one activity, closing one stopped detection in the others until the
  next touch.
- Typing on an on-screen keyboard didn't count as activity.
- `onIdle` and `onWarning` kept calling the lambda from the first composition, with outdated values.
- A changed `idleTimeout` or `warningTimeout` was ignored.
- `onWarning` ran up to five seconds late, and a long `checkInterval` could delay `onIdle` too.
- `IdleBanner` and `IdleWarningInline` disappeared before the tap on their button was complete, so
  `onDismiss` and `onAction` never ran.
- `disableBackgroundDetection()`, `interactionDebounce()` and `disableInteractionDebounce()` had no
  effect.
- A config without `enableLogging()` switched off logging that the app had switched on.
- Resetting the timer from inside `onIdle` left the state idle.
- Reading `progress` or `elapsedTime` with an infinite timeout crashed, which broke Compose previews.
- `remainingPercentage` was one too low for some values.
- An animation under a resting mouse kept the session alive.
- The library crashed on start in apps that initialize WorkManager themselves but hadn't done so yet.

### Added

- `Modifier.resetIdleOnInteraction()` for dialogs, popups, menus and bottom sheets.
- A `visible` parameter on `IdleWarningDialog`, `IdleBanner` and `IdleWarningInline`.
- `LocalIdleReset` can be called from any thread.

### Changed

- `checkInterval` now only sets how often `LocalIdleTimerState` is updated.
- The library sleeps until the next deadline instead of polling, and no longer writes to disk.
- Built with Gradle 9.9, Android Gradle plugin 9.5, Kotlin 2.5 and Compose 1.13.
- **`minSdk` is 24** (was 21), which Material 3 1.5 needs, and apps need `compileSdk` 37.1.

### Deprecated

- `persistenceDebounce()` does nothing any more.

### Removed

- The dependencies on WorkManager, AppCompat, Material Components, Core KTX and the Compose preview
  tooling.

## 0.2.0

- Warning period before the idle timeout, with the `onWarning` callback.
- `LocalIdleTimerState` and `IdleTimerState` for countdowns.

## 0.1.0

- Type-safe `IdleOrigin`, `IdleDetectorConfig` with a builder, configurable logging and ready-made
  UI components.

## 0.0.5

- First release.
