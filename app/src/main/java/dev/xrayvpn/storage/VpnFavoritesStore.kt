package dev.xrayvpn.storage

import android.content.Context

/**
 * Local-only favourites for the home node list. Keys are scoped by subscription id so the same
 * provider node can be favourited independently in two subscriptions.
 */
internal class VpnFavoritesStore(context: Context) {
    private val preferences = context.getSharedPreferences("vpn_home_favorites", Context.MODE_PRIVATE)

    fun load(): Set<String> = preferences.getStringSet(KEY, emptySet())?.toSet().orEmpty()

    fun toggle(key: String): Set<String> {
        val next = load().toMutableSet()
        if (!next.add(key)) next.remove(key)
        preferences.edit().putStringSet(KEY, next).apply()
        return next
    }

    private companion object {
        const val KEY = "favorite_profiles"
    }
}
