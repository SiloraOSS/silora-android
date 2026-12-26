package org.siloserver.silo.common.livetv

import android.content.SharedPreferences

/** Only the locally generated keys of a selected category participate in a checked write or rollback. */
class LiveTvPreferenceChange(
    private val prefs: SharedPreferences,
    private val values: Map<String, Any>,
    private val refresh: () -> Unit = {},
) : LiveTvSettingsChange {
    private val before = snapshot()
    private var attempted = false

    private fun snapshot() = prefs.all.filterKeys { it in values }

    override fun apply() = synchronized(prefs) {
        if (values.isEmpty()) return@synchronized
        check(snapshot() == before)
        attempted = true
        check(prefs.edit().putLiveValues(values).commit())
        refresh()
    }

    override fun rollback() = synchronized(prefs) {
        if (!attempted) return@synchronized
        // A failed commit can still change the in-memory preference values.
        val edit = prefs.edit()
        for (key in values.keys - before.keys) edit.remove(key)
        try {
            check(edit.putLiveValues(before).commit())
        } finally {
            refresh()
        }
        attempted = false
    }
}

fun SharedPreferences.Editor.putLiveValues(values: Map<String, *>) = apply {
    for ((key, value) in values) {
        when (value) {
            is String -> putString(key, value)
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            else -> error("Invalid Live TV setting")
        }
    }
}
