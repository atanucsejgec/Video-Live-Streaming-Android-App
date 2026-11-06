package com.ctpl.livestreamer.ui

enum class GoLiveError { NAME_MISSING, TITLE_MISSING, NAME_TOO_LONG, TITLE_TOO_LONG }

const val MAX_NAME_CHARS = 50
const val MAX_TITLE_CHARS = 100

/** Same rules as the API: trimmed, 1 to 50 and 1 to 100 characters, counted by code points. */
fun validateGoLive(name: String, title: String): GoLiveError? {
    val n = name.trim()
    val t = title.trim()
    return when {
        n.isEmpty() -> GoLiveError.NAME_MISSING
        n.codePointCount(0, n.length) > MAX_NAME_CHARS -> GoLiveError.NAME_TOO_LONG
        t.isEmpty() -> GoLiveError.TITLE_MISSING
        t.codePointCount(0, t.length) > MAX_TITLE_CHARS -> GoLiveError.TITLE_TOO_LONG
        else -> null
    }
}

fun GoLiveError.message(): String = when (this) {
    GoLiveError.NAME_MISSING -> "Enter your name"
    GoLiveError.TITLE_MISSING -> "Enter a title for the stream"
    GoLiveError.NAME_TOO_LONG -> "Name can be at most $MAX_NAME_CHARS characters"
    GoLiveError.TITLE_TOO_LONG -> "Title can be at most $MAX_TITLE_CHARS characters"
}
