package com.raiz.app.data.stellar

import android.content.SharedPreferences

/**
 * Unas preferencias de Android en memoria (C6), para lo que guarda `SecureWalletStore`: textos y
 * números. [edits] cuenta las escrituras aplicadas; lo que nadie usa hace fallar el test.
 */
class FakeSharedPreferences(vararg initial: Pair<String, Any>) : SharedPreferences {
    val values: MutableMap<String, Any> = mutableMapOf(*initial)
    var edits = 0
        private set

    override fun getAll(): Map<String, *> = values.toMap()
    override fun contains(key: String): Boolean = key in values
    override fun getString(key: String, default: String?): String? = values[key] as String? ?: default
    override fun getLong(key: String, default: Long): Long = values[key] as Long? ?: default
    override fun getInt(key: String, default: Int): Int = unused()
    override fun getFloat(key: String, default: Float): Float = unused()
    override fun getBoolean(key: String, default: Boolean): Boolean = unused()
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? = unused()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Unit = unused()
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Unit = unused()

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = mutableListOf<(MutableMap<String, Any>) -> Unit>()

        private fun change(step: (MutableMap<String, Any>) -> Unit): SharedPreferences.Editor {
            pending += step
            return this
        }

        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            if (value == null) remove(key) else change { it[key] = value }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = change { it[key] = value }
        override fun remove(key: String): SharedPreferences.Editor = change { it.remove(key) }
        override fun clear(): SharedPreferences.Editor = change { it.clear() }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = unused()
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = unused()
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = unused()
        override fun putStringSet(key: String, value: Set<String>?): SharedPreferences.Editor = unused()

        override fun commit(): Boolean {
            pending.forEach { it(values) }
            edits++
            return true
        }

        override fun apply() {
            commit()
        }
    }

    private fun unused(): Nothing = throw AssertionError("las preferencias de mentira no guardan ese tipo")
}
