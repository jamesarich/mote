package dev.mote.client

import platform.Foundation.NSUserDefaults

/** [Settings] in NSUserDefaults, under one key prefix per [name]. */
class IosSettings(private val name: String) : Settings {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun getString(key: String): String? = defaults.stringForKey("$name.$key")

    override fun putString(key: String, value: String) = defaults.setObject(value, forKey = "$name.$key")
}

