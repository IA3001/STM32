package com.miningtruck.experiment.hmi

import android.content.SharedPreferences
import androidx.core.content.edit

internal class PrefsKeyValueStore(private val preferences: SharedPreferences) : KeyValueStore {
    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putStrings(values: Map<String, String>) {
        preferences.edit {
            values.forEach { (key, value) -> putString(key, value) }
        }
    }

    override fun remove(keys: Collection<String>) {
        preferences.edit {
            keys.forEach(::remove)
        }
    }
}
