package dev.mote.client

import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.key.KeyEvent
import dev.mote.protocol.Keys
import java.awt.event.KeyEvent as Awt

private val plain = mapOf(
    Awt.VK_ENTER to Keys.ENTER,
    Awt.VK_BACK_SPACE to Keys.DEL,
    Awt.VK_DELETE to Keys.FORWARD_DEL,
    Awt.VK_TAB to Keys.TAB,
    Awt.VK_SPACE to Keys.SPACE,
    Awt.VK_ESCAPE to Keys.ESCAPE,
    Awt.VK_UP to Keys.DPAD_UP,
    Awt.VK_DOWN to Keys.DPAD_DOWN,
    Awt.VK_LEFT to Keys.DPAD_LEFT,
    Awt.VK_RIGHT to Keys.DPAD_RIGHT,
    Awt.VK_CAPS_LOCK to Keys.CAPS_LOCK,
    Awt.VK_COMMA to Keys.COMMA,
    Awt.VK_PERIOD to Keys.PERIOD,
    Awt.VK_MINUS to Keys.MINUS,
    Awt.VK_EQUALS to Keys.EQUALS,
    Awt.VK_OPEN_BRACKET to Keys.LEFT_BRACKET,
    Awt.VK_CLOSE_BRACKET to Keys.RIGHT_BRACKET,
    Awt.VK_BACK_SLASH to Keys.BACKSLASH,
    Awt.VK_SEMICOLON to Keys.SEMICOLON,
    Awt.VK_QUOTE to Keys.APOSTROPHE,
    Awt.VK_SLASH to Keys.SLASH,
    Awt.VK_BACK_QUOTE to Keys.GRAVE,
    Awt.VK_PAGE_UP to Keys.PAGE_UP,
    Awt.VK_PAGE_DOWN to Keys.PAGE_DOWN,
    Awt.VK_HOME to Keys.MOVE_HOME,
    Awt.VK_END to Keys.MOVE_END,
)

// Left code first, right code second.
private val sided = mapOf(
    Awt.VK_SHIFT to (Keys.SHIFT_LEFT to Keys.SHIFT_RIGHT),
    Awt.VK_CONTROL to (Keys.CTRL_LEFT to Keys.CTRL_RIGHT),
    Awt.VK_ALT to (Keys.ALT_LEFT to Keys.ALT_RIGHT),
    Awt.VK_ALT_GRAPH to (Keys.ALT_RIGHT to Keys.ALT_RIGHT),
    Awt.VK_META to (Keys.META_LEFT to Keys.META_RIGHT),
    Awt.VK_WINDOWS to (Keys.META_LEFT to Keys.META_RIGHT),
)

/** The Android keycode the wire carries for a desktop key event, or null for a key the hosts do not map. */
fun androidKeyCode(event: KeyEvent): Int? {
    val awt = event.awtEventOrNull ?: return null
    val code = awt.keyCode
    return when (code) {
        in Awt.VK_A..Awt.VK_Z -> Keys.A + (code - Awt.VK_A)
        in Awt.VK_0..Awt.VK_9 -> Keys.DIGIT_0 + (code - Awt.VK_0)
        in Awt.VK_F1..Awt.VK_F12 -> Keys.F1 + (code - Awt.VK_F1)
        else -> plain[code] ?: sided[code]?.let { (left, right) ->
            if (awt.keyLocation == Awt.KEY_LOCATION_RIGHT) right else left
        }
    }
}
