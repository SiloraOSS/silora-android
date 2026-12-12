package org.siloserver.silo.common.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UiStyle(val id: String, val tvOnly: Boolean = false) {
    Default("default"),
    Silo("silo"),
    SiloBlue("silo_blue"),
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

/** The app's appearance is local to this installation, across accounts and profiles. */
class UiStyleStore(context: Context) {
    private val preferences = context.getSharedPreferences("silora_appearance", Context.MODE_PRIVATE)
    private val selected = MutableStateFlow(UiStyle.fromId(preferences.getString(KEY, null)))
    val style = selected.asStateFlow()

    fun select(style: UiStyle) {
        preferences.edit().putString(KEY, style.id).apply()
        selected.value = style
    }

    private companion object {
        const val KEY = "ui_style"
    }
}
