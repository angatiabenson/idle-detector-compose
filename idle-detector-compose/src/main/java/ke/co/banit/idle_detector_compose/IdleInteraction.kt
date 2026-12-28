package ke.co.banit.idle_detector_compose

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.unit.IntSize
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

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

internal val LocalIdleDetector = staticCompositionLocalOf<IdleDetector?> { null }

/**
 * Counts touch, mouse and hardware key input on this element as user activity.
 *
 * [IdleDetectorProvider] already does this for its own content. Dialogs, popups, dropdown menus and
 * bottom sheets are separate windows whose touches never reach the provider, so add this modifier
 * to their content if using them should keep the session alive:
 *
 * ```kotlin
 * ModalBottomSheet(
 *     onDismissRequest = onDismiss,
 *     modifier = Modifier.resetIdleOnInteraction(),
 * ) {
 *     PaymentForm()
 * }
 * ```
 *
 * Text typed with an on-screen keyboard is counted everywhere inside the provider, dialogs
 * included, without this modifier. Outside an [IdleDetectorProvider] the modifier does nothing.
 *
 * It only observes input and never consumes it.
 */
fun Modifier.resetIdleOnInteraction(): Modifier = this then IdleInputElement

private data object IdleInputElement : ModifierNodeElement<IdleInputNode>() {
    override fun create() = IdleInputNode()

    override fun update(node: IdleInputNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "resetIdleOnInteraction"
    }
}

private class IdleInputNode :
    Modifier.Node(),
    PointerInputModifierNode,
    KeyInputModifierNode,
    CompositionLocalConsumerModifierNode {

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass == PointerEventPass.Initial && pointerEvent.isFromUser()) reportInput()
    }

    override fun onCancelPointerInput() = Unit

    override fun onPreKeyEvent(event: KeyEvent): Boolean {
        reportInput()
        return false
    }

    override fun onKeyEvent(event: KeyEvent): Boolean = false

    private fun reportInput() {
        currentValueOf(LocalIdleDetector)?.onUserInput()
    }
}

/**
 * Compose repeats the last move or hover event whenever the layout under a pointer changes. Without
 * this check, an animation under a resting mouse would keep the session alive for ever.
 */
private fun PointerEvent.isFromUser(): Boolean = when (type) {
    PointerEventType.Move, PointerEventType.Enter, PointerEventType.Exit ->
        changes.any { it.positionChangedIgnoreConsumed() }

    else -> true
}

/**
 * Reports typing on an on-screen keyboard. Such keyboards edit the text through an
 * [InputConnection] in their own window, so the app sees neither touches nor key events.
 */
internal class IdleTextInputInterceptor(private val onInput: () -> Unit) : PlatformTextInputInterceptor {
    override suspend fun interceptStartInputMethod(
        request: PlatformTextInputMethodRequest,
        nextHandler: PlatformTextInputSession,
    ): Nothing {
        nextHandler.startInputMethod(
            object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
                    request.createInputConnection(outAttributes).reportingInput(onInput)
            }
        )
    }
}

/**
 * Wraps the connection so that [onInput] is called for each edit that a user makes.
 *
 * This is a proxy rather than an `InputConnectionWrapper` because newer Android versions keep adding
 * ways to edit text, and each would need an override that older versions can't load.
 */
internal fun InputConnection.reportingInput(onInput: () -> Unit): InputConnection {
    val target = this
    return Proxy.newProxyInstance(
        InputConnection::class.java.classLoader,
        arrayOf(InputConnection::class.java),
    ) { _, method, args ->
        if (method.name in USER_EDITS) onInput()
        try {
            method.invoke(target, *args.orEmpty())
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    } as InputConnection
}

/** The [InputConnection] calls that a keyboard makes because the user did something. */
private val USER_EDITS = setOf(
    "commitCompletion",
    "commitContent",
    "commitCorrection",
    "commitText",
    "deleteSurroundingText",
    "deleteSurroundingTextInCodePoints",
    "performContextMenuAction",
    "performEditorAction",
    "performHandwritingGesture",
    "replaceText",
    "sendKeyEvent",
    "setComposingText",
    "setSelection",
)
