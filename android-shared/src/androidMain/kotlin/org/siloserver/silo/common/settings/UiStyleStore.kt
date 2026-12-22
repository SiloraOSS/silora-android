package org.siloserver.silo.common.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.siloserver.silo.common.store.AccountScopedKeys
import org.siloserver.silo.network.ServerRegistry

enum class UiStyle(val id: String, val tvOnly: Boolean = false) {
    Default("default"),
    Silo("silo"),
    SiloraBlue("silo_blue"), // Keep existing profile selections after the rename.
    Sigma("sigma"),
    SiloraPurple("silora_purple"),
    BatmanComic("batman_comic"),
    BatmanDarkKnight("batman_dark_knight"),
    Joker("joker"),
    // Preserve the saved selections for the previously named Pokémon variants.
    SiloraRed("pokemon"),
    Pokemon("pokemon_yellow"),
    Seahawks("seahawks"),
    SiloraAmber("silora_amber"),
    VideoClub("video_club"),
    HiFi("hi_fi"),
    MidnightCinema("midnight_cinema"),
    Aurora("aurora"),
    Blueprint("blueprint"),
    Spotlight("spotlight", tvOnly = true);

    companion object {
        fun fromId(id: String?): UiStyle = entries.firstOrNull { it.id == id } ?: Default
    }
}

/** Profile styles on this installation, with the former device-wide choice as the fallback. */
class UiStyleStore(context: Context, private val registry: ServerRegistry) {
    private val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val style: Flow<UiStyle> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(currentStyle())
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        val profileChanges = launch {
            registry.activeEntry.collect { trySend(currentStyle()) }
        }
        awaitClose {
            profileChanges.cancel()
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }.conflate().distinctUntilChanged()

    fun currentStyle(): UiStyle {
        val profileStyleId = profileKey()?.let { preferences.getString(it, null) }
        return UiStyle.fromId(profileStyleId ?: preferences.getString(LEGACY_STYLE_KEY, null))
    }

    fun select(style: UiStyle) {
        val key = profileKey() ?: return
        preferences.edit().putString(key, style.id).apply()
    }

    private fun profileKey(): String? {
        val server = registry.activeEntry.value ?: return null
        val accountId = server.accountId?.takeIf(String::isNotBlank) ?: return null
        val profileId = server.profileId?.takeIf(String::isNotBlank) ?: return null
        return AccountScopedKeys.identity(server.id, accountId, profileId) + ".ui_style"
    }

    companion object {
        internal const val PREFS_NAME = "silora_appearance"
        private const val LEGACY_STYLE_KEY = "ui_style"
    }
}
