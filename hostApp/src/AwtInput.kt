package dev.mote.host

import dev.mote.protocol.Pointer
import dev.mote.server.InputSink
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import kotlin.math.roundToInt

private const val PASTE_QUIET_MILLIS = 1500L
private const val PASTE_SETTLE_MILLIS = 150L

/** Drives the desktop with [Robot]. Text is typed with key events where a US layout can, and pasted otherwise. */
class AwtInput(private val displays: AwtDisplays, private val clipboard: AwtClipboard) : InputSink {
    private val robot = Robot().apply { autoDelay = 0 }
    private val pasteKey = if (System.getProperty("os.name").startsWith("Mac")) KeyEvent.VK_META else KeyEvent.VK_CONTROL

    override fun pointerMove(displayId: Int, x: Float, y: Float) {
        val bounds = displays.bounds(displayId) ?: return
        synchronized(robot) {
            robot.mouseMove(bounds.x + (x * (bounds.width - 1)).roundToInt(), bounds.y + (y * (bounds.height - 1)).roundToInt())
        }
    }

    override fun button(button: Int, down: Boolean) {
        val mask = when (button) {
            Pointer.LEFT -> InputEvent.BUTTON1_DOWN_MASK
            Pointer.RIGHT -> InputEvent.BUTTON3_DOWN_MASK
            Pointer.MIDDLE -> InputEvent.BUTTON2_DOWN_MASK
            else -> return
        }
        synchronized(robot) { if (down) robot.mousePress(mask) else robot.mouseRelease(mask) }
    }

    /** Robot's wheel counts positive toward the user, which is down; Android's positive is up. */
    override fun scroll(dx: Int, dy: Int) {
        synchronized(robot) {
            if (dy != 0) robot.mouseWheel(-dy)
            if (dx != 0) {
                robot.keyPress(KeyEvent.VK_SHIFT)
                try {
                    robot.mouseWheel(dx)
                } finally {
                    robot.keyRelease(KeyEvent.VK_SHIFT)
                }
            }
        }
    }

    override fun key(keyCode: Int, down: Boolean) {
        val vk = AwtKeys.vk(keyCode) ?: return
        synchronized(robot) {
            try {
                if (down) robot.keyPress(vk) else robot.keyRelease(vk)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    override fun text(text: String) {
        var rest = 0
        val pasted = StringBuilder()
        while (rest < text.length) {
            val char = text[rest]
            val stroke = when (char) {
                '\n' -> AwtKeys.Stroke(KeyEvent.VK_ENTER, false)
                '\t' -> AwtKeys.Stroke(KeyEvent.VK_TAB, false)
                else -> AwtKeys.stroke(char)
            }
            if (stroke != null) {
                paste(pasted)
                type(stroke)
            } else if (char >= ' ') {
                pasted.append(char)
            }
            rest++
        }
        paste(pasted)
    }

    private fun type(stroke: AwtKeys.Stroke) {
        synchronized(robot) {
            if (stroke.shift) robot.keyPress(KeyEvent.VK_SHIFT)
            robot.keyPress(stroke.vk)
            robot.keyRelease(stroke.vk)
            if (stroke.shift) robot.keyRelease(KeyEvent.VK_SHIFT)
        }
    }

    private fun paste(pending: StringBuilder) {
        if (pending.isEmpty()) return
        val saved = clipboard.snapshot()
        clipboard.writeQuietly(pending.toString(), PASTE_QUIET_MILLIS)
        pending.setLength(0)
        synchronized(robot) {
            robot.keyPress(pasteKey)
            robot.keyPress(KeyEvent.VK_V)
            robot.keyRelease(KeyEvent.VK_V)
            robot.keyRelease(pasteKey)
        }
        Thread.sleep(PASTE_SETTLE_MILLIS)
        clipboard.restore(saved)
    }
}
