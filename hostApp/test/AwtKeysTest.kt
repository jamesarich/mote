package dev.mote.host

import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// Android codes are the KEYCODE_* values of android.view.KeyEvent; VK codes are the java.awt.event.KeyEvent constants.
class AwtKeysTest {
    @Test
    fun androidKeycodesMapToTheirAwtKeys() {
        assertEquals(KeyEvent.VK_0, AwtKeys.vk(7))
        assertEquals(KeyEvent.VK_9, AwtKeys.vk(16))
        assertEquals(KeyEvent.VK_A, AwtKeys.vk(29))
        assertEquals(KeyEvent.VK_Z, AwtKeys.vk(54))
        assertEquals(KeyEvent.VK_F1, AwtKeys.vk(131))
        assertEquals(KeyEvent.VK_F12, AwtKeys.vk(142))
        assertEquals(KeyEvent.VK_ENTER, AwtKeys.vk(66))
        assertEquals(KeyEvent.VK_BACK_SPACE, AwtKeys.vk(67))
        assertEquals(KeyEvent.VK_DELETE, AwtKeys.vk(112))
        assertEquals(KeyEvent.VK_SLASH, AwtKeys.vk(76))
        assertEquals(KeyEvent.VK_BACK_SLASH, AwtKeys.vk(73))
        assertNull(AwtKeys.vk(0))
    }

    @Test
    fun printableAsciiIsTypedWithTheShiftAUsLayoutNeeds() {
        assertEquals(KeyEvent.VK_A, AwtKeys.stroke('a')?.vk)
        assertEquals(false, AwtKeys.stroke('a')?.shift)
        assertEquals(KeyEvent.VK_A, AwtKeys.stroke('A')?.vk)
        assertEquals(true, AwtKeys.stroke('A')?.shift)
        assertEquals(KeyEvent.VK_1, AwtKeys.stroke('!')?.vk)
        assertEquals(true, AwtKeys.stroke('!')?.shift)
        assertEquals(KeyEvent.VK_SLASH, AwtKeys.stroke('?')?.vk)
        assertEquals(true, AwtKeys.stroke('?')?.shift)
        assertEquals(KeyEvent.VK_QUOTE, AwtKeys.stroke('\'')?.vk)
        assertEquals(true, AwtKeys.stroke('"')?.shift)
        assertNull(AwtKeys.stroke('\u00e9'))
    }
}
