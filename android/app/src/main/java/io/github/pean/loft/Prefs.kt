package io.github.pean.loft

import android.content.SharedPreferences
import androidx.core.content.edit

/** What loft remembers between launches, in the phone's preferences. */
class Prefs(private val prefs: SharedPreferences) {
    fun string(key: String): String? = prefs.getString(key, null)

    fun putString(key: String, value: String?) = prefs.edit { putString(key, value) }

    fun strings(key: String): Set<String> = prefs.getStringSet(key, emptySet())!!.toSet()

    fun putStrings(key: String, value: Set<String>) = prefs.edit { putStringSet(key, value) }
}
