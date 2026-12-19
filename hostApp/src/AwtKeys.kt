package dev.mote.host

import dev.mote.protocol.Keys
import java.awt.event.KeyEvent

/** Android keycodes to `java.awt.event.KeyEvent` VK codes. */
object AwtKeys {
    fun vk(keyCode: Int): Int? = when (keyCode) {
        in Keys.DIGIT_0..Keys.DIGIT_0 + 9 -> KeyEvent.VK_0 + (keyCode - Keys.DIGIT_0)
        in Keys.A..Keys.A + 25 -> KeyEvent.VK_A + (keyCode - Keys.A)
        in Keys.F1..Keys.F1 + 11 -> KeyEvent.VK_F1 + (keyCode - Keys.F1)
        Keys.DPAD_UP -> KeyEvent.VK_UP
        Keys.DPAD_DOWN -> KeyEvent.VK_DOWN
        Keys.DPAD_LEFT -> KeyEvent.VK_LEFT
        Keys.DPAD_RIGHT -> KeyEvent.VK_RIGHT
        Keys.COMMA -> KeyEvent.VK_COMMA
        Keys.PERIOD -> KeyEvent.VK_PERIOD
        Keys.ALT_LEFT, Keys.ALT_RIGHT -> KeyEvent.VK_ALT
        Keys.SHIFT_LEFT, Keys.SHIFT_RIGHT -> KeyEvent.VK_SHIFT
        Keys.TAB -> KeyEvent.VK_TAB
        Keys.SPACE -> KeyEvent.VK_SPACE
        Keys.ENTER -> KeyEvent.VK_ENTER
        Keys.DEL -> KeyEvent.VK_BACK_SPACE
        Keys.GRAVE -> KeyEvent.VK_BACK_QUOTE
        Keys.MINUS -> KeyEvent.VK_MINUS
        Keys.EQUALS -> KeyEvent.VK_EQUALS
        Keys.LEFT_BRACKET -> KeyEvent.VK_OPEN_BRACKET
        Keys.RIGHT_BRACKET -> KeyEvent.VK_CLOSE_BRACKET
        Keys.BACKSLASH -> KeyEvent.VK_BACK_SLASH
        Keys.SEMICOLON -> KeyEvent.VK_SEMICOLON
        Keys.APOSTROPHE -> KeyEvent.VK_QUOTE
        Keys.SLASH -> KeyEvent.VK_SLASH
        Keys.PAGE_UP -> KeyEvent.VK_PAGE_UP
        Keys.PAGE_DOWN -> KeyEvent.VK_PAGE_DOWN
        Keys.ESCAPE -> KeyEvent.VK_ESCAPE
        Keys.FORWARD_DEL -> KeyEvent.VK_DELETE
        Keys.CTRL_LEFT, Keys.CTRL_RIGHT -> KeyEvent.VK_CONTROL
        Keys.CAPS_LOCK -> KeyEvent.VK_CAPS_LOCK
        Keys.META_LEFT, Keys.META_RIGHT -> KeyEvent.VK_WINDOWS
        Keys.MOVE_HOME -> KeyEvent.VK_HOME
        Keys.MOVE_END -> KeyEvent.VK_END
        else -> null
    }

    private const val UNSHIFTED = "`1234567890-=[]\\;',./"
    private const val SHIFTED = "~!@#\$%^&*()_+{}|:\"<>?"

    /** A US layout key press that types [char], or null for anything outside printable ASCII. */
    fun stroke(char: Char): Stroke? = when (char) {
        in 'a'..'z' -> Stroke(KeyEvent.VK_A + (char - 'a'), false)
        in 'A'..'Z' -> Stroke(KeyEvent.VK_A + (char - 'A'), true)
        ' ' -> Stroke(KeyEvent.VK_SPACE, false)
        else -> {
            val plain = UNSHIFTED.indexOf(char)
            val shifted = SHIFTED.indexOf(char)
            when {
                plain >= 0 -> vkOfPlain(UNSHIFTED[plain])?.let { Stroke(it, false) }
                shifted >= 0 -> vkOfPlain(UNSHIFTED[shifted])?.let { Stroke(it, true) }
                else -> null
            }
        }
    }

    private fun vkOfPlain(char: Char): Int? = when (char) {
        in '0'..'9' -> KeyEvent.VK_0 + (char - '0')
        '`' -> KeyEvent.VK_BACK_QUOTE
        '-' -> KeyEvent.VK_MINUS
        '=' -> KeyEvent.VK_EQUALS
        '[' -> KeyEvent.VK_OPEN_BRACKET
        ']' -> KeyEvent.VK_CLOSE_BRACKET
        '\\' -> KeyEvent.VK_BACK_SLASH
        ';' -> KeyEvent.VK_SEMICOLON
        '\'' -> KeyEvent.VK_QUOTE
        ',' -> KeyEvent.VK_COMMA
        '.' -> KeyEvent.VK_PERIOD
        '/' -> KeyEvent.VK_SLASH
        else -> null
    }

    class Stroke(val vk: Int, val shift: Boolean)
}
