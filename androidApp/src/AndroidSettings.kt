package dev.mote.client

import android.content.Context

/** [Settings] in a named SharedPreferences file. */
class AndroidSettings(context: Context, name: String) : Settings {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()

    // Toggles were saved as booleans before settings were shared with other platforms.
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
}
