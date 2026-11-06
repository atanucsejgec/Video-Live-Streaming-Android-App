package com.ctpl.liveviewer.data

import android.content.Context
import java.util.UUID

/** Holds the anonymous viewer id: created once, then reused so heartbeats count one viewer. */
class Prefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("viewer", Context.MODE_PRIVATE)

    fun viewerId(): String {
        prefs.getString(KEY_VIEWER_ID, null)?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_VIEWER_ID, id).apply()
        return id
    }

    private companion object {
        const val KEY_VIEWER_ID = "viewer_id"
    }
}
