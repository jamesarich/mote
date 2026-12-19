package dev.mote.client

import android.content.Context

/** [Settings] in a named SharedPreferences file. */
class AndroidSettings(context: Context, name: String) : Settings {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
}
