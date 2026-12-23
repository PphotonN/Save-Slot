package com.saveslot.app.ui.util

import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Ukrainian date and size formatting for the notes journal and settings screen. */

private val UKRAINIAN = Locale.forLanguageTag("uk-UA")

fun formatDate(timestamp: Long): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM, UKRAINIAN).format(Date(timestamp))

fun formatDateTime(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, UKRAINIAN)
        .format(Date(timestamp))

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes Б"
    bytes < 1024 * 1024 -> String.format(UKRAINIAN, "%.1f КБ", bytes / 1024.0)
    else -> String.format(UKRAINIAN, "%.1f МБ", bytes / (1024.0 * 1024.0))
}

/** "1 гра", "3 гри", "12 ігор": Ukrainian plural for a count of games. */
fun gamesCount(count: Int): String {
    val lastTwo = count % 100
    val last = count % 10
    val word = when {
        lastTwo in 11..14 -> "ігор"
        last == 1 -> "гра"
        last in 2..4 -> "гри"
        else -> "ігор"
    }
    return "$count $word"
}
