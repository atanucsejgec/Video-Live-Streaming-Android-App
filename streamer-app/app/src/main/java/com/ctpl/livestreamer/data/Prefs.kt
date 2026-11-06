package com.ctpl.livestreamer.data

import android.content.Context

/** Remembers the streamer's name between launches. The title is new every time. */
class Prefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("streamer", Context.MODE_PRIVATE)

    var name: String
        get() = prefs.getString(KEY_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NAME, value).apply()

    private companion object {
        const val KEY_NAME = "name"
    }
}
