package com.saveslot.app.data.local

import android.content.Context
import com.saveslot.app.domain.model.Game
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The last games the home rail found, kept so the next launch has a shelf to show at once.
 *
 * A fresh selection takes several seconds of Wikidata queries; with this the rail opens full —
 * covers already cached, cartridges already rendered — and new finds are appended behind it.
 * Each save keeps the newest finds, so the opening shelf changes from launch to launch.
 */
class DiscoverSnapshot(context: Context, private val serializer: GameSerializer) {

    private val file = File(context.filesDir, "discover-snapshot.jsonl")

    suspend fun load(): List<Game> = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.exists()) return@runCatching emptyList()
            file.readLines().mapNotNull { line -> line.takeIf { it.isNotBlank() }?.let(serializer::decode) }
        }.getOrDefault(emptyList())
    }

    /** Drops the saved picks, e.g. when artwork rules change and their covers may be wrong. */
    fun clear() {
        runCatching { file.delete() }
    }

    suspend fun save(games: List<Game>) = withContext(Dispatchers.IO) {
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(games.joinToString("\n") { serializer.encode(it) })
            temp.renameTo(file)
        }
        Unit
    }
}
