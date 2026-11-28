package com.example.counter

import android.content.Context

/** Small UI choices that must survive a process restart, not just rotation. */
internal class UiPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    var playerHidden: Boolean
        get() = prefs.getBoolean("player_hidden", false)
        set(value) { prefs.edit().putBoolean("player_hidden", value).apply() }

    var inboxFilter: Int
        get() = prefs.getInt("inbox_filter", 0).coerceIn(0, 3)
        set(value) { prefs.edit().putInt("inbox_filter", value.coerceIn(0, 3)).apply() }
}
