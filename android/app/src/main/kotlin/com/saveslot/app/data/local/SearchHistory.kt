package com.saveslot.app.data.local

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The last few searches the user actually used — submitted, or that led to opening a game — so
 * the empty search tab offers them back. Typing alone records nothing: the as-you-type search
 * would otherwise fill the list with "sil", "sile", "silent".
 */
class SearchHistory(context: Context) {

    private val prefs = context.getSharedPreferences("search_history", Context.MODE_PRIVATE)

    private val _queries = MutableStateFlow(load())
    val queries: StateFlow<List<String>> = _queries.asStateFlow()

    fun remember(query: String) {
        val clean = query.trim().replace(Regex("\\s+"), " ")
        if (clean.length < MIN_LENGTH) return
        val next = (listOf(clean) + _queries.value.filterNot { it.equals(clean, ignoreCase = true) })
            .take(MAX_ENTRIES)
        if (next == _queries.value) return
        _queries.value = next
        prefs.edit().putString(KEY, next.joinToString(SEPARATOR)).apply()
    }

    fun clear() {
        _queries.value = emptyList()
        prefs.edit().remove(KEY).apply()
    }

    private fun load(): List<String> =
        prefs.getString(KEY, null)?.split(SEPARATOR)?.filter { it.isNotBlank() }.orEmpty()

    private companion object {
        const val KEY = "queries"
        const val SEPARATOR = "\u001F"
        const val MAX_ENTRIES = 8
        const val MIN_LENGTH = 2
    }
}
