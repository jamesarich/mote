package dev.mote.client

import platform.Foundation.NSUserDefaults
import platform.UIKit.UIPasteboard

/** [Settings] in NSUserDefaults, under one key prefix per [name]. */
class IosSettings(private val name: String) : Settings {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun getString(key: String): String? = defaults.stringForKey("$name.$key")

    override fun putString(key: String, value: String) = defaults.setObject(value, forKey = "$name.$key")
}

/** The general pasteboard. */
object IosClipboard : LocalClipboard {
    override fun read(): String? = UIPasteboard.generalPasteboard.string

    override fun write(label: String, text: String) {
        UIPasteboard.generalPasteboard.string = text
    }
}
