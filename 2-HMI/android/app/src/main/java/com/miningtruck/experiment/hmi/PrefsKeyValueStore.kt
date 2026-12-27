package com.miningtruck.experiment.hmi

import android.content.SharedPreferences

internal class PrefsKeyValueStore(private val preferences: SharedPreferences) : KeyValueStore {
    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putStrings(values: Map<String, String>) {
        val editor = preferences.edit()
        values.forEach { (key, value) -> editor.putString(key, value) }
        editor.apply()
    }

    override fun remove(keys: Collection<String>) {
        val editor = preferences.edit()
        keys.forEach { editor.remove(it) }
        editor.apply()
    }
}
