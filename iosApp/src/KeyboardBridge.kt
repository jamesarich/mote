@file:OptIn(ExperimentalComposeUiApi::class)

package dev.mote.client

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.mote.protocol.Keys

// The field keeps spaces to delete into, because iOS sends nothing for a backspace in an empty field.
private const val PAD = "                                "
private const val PAD_MIN = 16
private const val PAD_MAX = 4096

/**
 * An invisible text field that raises the on-screen keyboard, or lowers it when it is up, each time [request] changes and forwards what is typed to
 * [session]: new text as text, a deleted character as a backspace, a return as Enter.
 */
@Composable
fun KeyboardBridge(session: Session, request: Int) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val state = rememberTextFieldState(PAD, TextRange(PAD.length))
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        if (request == 0) return@LaunchedEffect
        if (focused) {
            focusManager.clearFocus()
            keyboard?.hide()
        } else {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(state, session) {
        var before = PAD
        snapshotFlow { state.text.toString() }.collect { after ->
            var same = 0
            while (same < before.length && same < after.length && before[same] == after[same]) same++
            repeat(before.length - same) {
                session.key(true, Keys.DEL)
                session.key(false, Keys.DEL)
            }
            after.substring(same).split('\n').forEachIndexed { index, line ->
                if (index > 0) {
                    session.key(true, Keys.ENTER)
                    session.key(false, Keys.ENTER)
                }
                if (line.isNotEmpty()) session.link?.text(line)
            }
            if (after.length in PAD_MIN..PAD_MAX) {
                before = after
            } else {
                before = PAD
                state.setTextAndPlaceCursorAtEnd(PAD)
            }
        }
    }
    BasicTextField(
        state = state,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
        modifier = Modifier.size(1.dp).alpha(0f).onFocusChanged { focused = it.isFocused }.focusRequester(focus),
    )
}
