package com.mihwar.browser

import android.content.Context
import android.content.SharedPreferences

class MihwarMemoryStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("mihwar_persistent_memory_v8", Context.MODE_PRIVATE)

    fun save(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    fun load(key: String, defaultVal: String = ""): String {
        return prefs.getString(key, defaultVal) ?: defaultVal
    }

    fun saveInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    fun loadInt(key: String, defaultVal: Int = 0): Int {
        return prefs.getInt(key, defaultVal)
    }

    fun saveBool(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    fun loadBool(key: String, defaultVal: Boolean = false): Boolean {
        return prefs.getBoolean(key, defaultVal)
    }

    fun saveStringSet(key: String, values: Set<String>) {
        prefs.edit().putStringSet(key, HashSet(values)).apply()
    }

    fun loadStringSet(key: String): Set<String> {
        return prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()
    }
}
