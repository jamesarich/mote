package dev.mote.host

import dev.mote.protocol.DisplayInfo
import dev.mote.server.DisplayList
import java.awt.GraphicsEnvironment
import java.awt.Rectangle

/** The screens of the desktop, identified by their position in the AWT device list. Sizes are in AWT's logical pixels. */
class AwtDisplays : DisplayList {
    override fun list(): List<DisplayInfo> {
        val environment = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val primary = environment.defaultScreenDevice
        return environment.screenDevices.mapIndexed { index, device ->
            val bounds = device.defaultConfiguration.bounds
            DisplayInfo(index, device.getIDstring(), bounds.width, bounds.height, device == primary)
        }
    }

    /** The desktop coordinates of display [id], or null when it is gone. */
    fun bounds(id: Int): Rectangle? =
        GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.getOrNull(id)?.defaultConfiguration?.bounds
}
