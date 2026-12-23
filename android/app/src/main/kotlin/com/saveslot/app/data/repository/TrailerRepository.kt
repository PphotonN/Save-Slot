package com.saveslot.app.data.repository

import com.saveslot.app.core.coroutines.suspendRunCatching
import com.saveslot.app.data.remote.media.SteamProvider
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.Trailer

/**
 * Trailers for the game page.
 *
 * Deliberately not persisted: trailers are always streamed, and the stream URLs a store hands out
 * carry tokens that age, so they are looked up fresh each time the page opens — one small request.
 *
 * Sources, in order: Steam's own trailers (playable in the app) for anything with a PC release, then
 * YouTube videos Wikidata links to the game. Everything else falls back to a YouTube search, which
 * the screen offers on its own.
 */
class TrailerRepository(
    private val steam: SteamProvider,
) {

    suspend fun trailers(game: Game): List<Trailer> {
        val store = suspendRunCatching { steam.trailers(game) }.getOrDefault(emptyList())
        val youtube = game.youtubeVideoIds.map { id ->
            Trailer(
                title = "YouTube",
                thumbnailUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                youtubeId = id,
            )
        }
        return store + youtube
    }

    companion object {
        /** A YouTube search for the game's trailer, for when no source has one. */
        fun youtubeSearchUrl(game: Game): String {
            val title = game.originalTitle.ifBlank { game.title }
            val query = listOfNotNull(title, game.year?.toString(), "trailer").joinToString(" ")
            return "https://www.youtube.com/results?search_query=" +
                java.net.URLEncoder.encode(query, "UTF-8")
        }

        fun youtubeWatchUrl(id: String): String = "https://www.youtube.com/watch?v=$id"
    }
}
