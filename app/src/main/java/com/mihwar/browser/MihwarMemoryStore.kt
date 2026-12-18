package com.mihwar.browser

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight key-value storage contract for simple non-sensitive preferences
 * and legacy migration reads/cleanup.
 */
interface KeyValueStore {
    fun save(key: String, value: String)
    fun load(key: String, defaultVal: String = ""): String
    fun saveInt(key: String, value: Int)
    fun loadInt(key: String, defaultVal: Int = 0): Int
    fun saveBool(key: String, value: Boolean)
    fun loadBool(key: String, defaultVal: Boolean = false): Boolean
    fun saveStringSet(key: String, values: Set<String>)
    fun loadStringSet(key: String): Set<String>
    fun remove(key: String)
    fun contains(key: String): Boolean
}

class MihwarMemoryStore(context: Context) : KeyValueStore {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("mihwar_persistent_memory_v8", Context.MODE_PRIVATE)

    override fun save(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun load(key: String, defaultVal: String): String {
        return prefs.getString(key, defaultVal) ?: defaultVal
    }

    override fun saveInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    override fun loadInt(key: String, defaultVal: Int): Int {
        return prefs.getInt(key, defaultVal)
    }

    override fun saveBool(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun loadBool(key: String, defaultVal: Boolean): Boolean {
        return prefs.getBoolean(key, defaultVal)
    }

    override fun saveStringSet(key: String, values: Set<String>) {
        prefs.edit().putStringSet(key, HashSet(values)).apply()
    }

    override fun loadStringSet(key: String): Set<String> {
        return prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun contains(key: String): Boolean = prefs.contains(key)
}
