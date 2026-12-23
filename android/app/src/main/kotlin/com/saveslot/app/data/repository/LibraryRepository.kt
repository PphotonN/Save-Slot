package com.saveslot.app.data.repository

import kotlinx.coroutines.sync.withLock
import com.saveslot.app.data.local.CollectionDao
import com.saveslot.app.data.local.GameSerializer
import com.saveslot.app.data.local.RecentGameEntity
import com.saveslot.app.data.local.RecentGamesDao
import com.saveslot.app.data.local.toDomain
import com.saveslot.app.data.local.toEntity
import com.saveslot.app.domain.model.CollectionEntry
import com.saveslot.app.domain.model.CollectionFilter
import com.saveslot.app.domain.model.CopyFormat
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.Note
import com.saveslot.app.domain.model.NoteType
import com.saveslot.app.domain.model.NoteWithGame
import com.saveslot.app.domain.model.PlayStatus
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * The user's own data: collection entries, notes and recently viewed games.
 *
 * This is the only state in the app that cannot be re-fetched, so writes are immediate and reads
 * are exposed as Flows that the UI observes rather than snapshots it has to refresh.
 */
class LibraryRepository(
    private val collectionDao: CollectionDao,
    private val recentGamesDao: RecentGamesDao,
    private val serializer: GameSerializer,
    private val clock: Clock = Clock.System,
    /**
     * Where payload decoding and list assembly run.
     *
     * Flow operators execute in the *collector's* context, and these flows are collected by
     * `stateIn(viewModelScope)` — the main thread. Without moving the work off it, every note edit
     * would re-parse every collection game's JSON on the UI thread and drop frames.
     */
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    /**
     * Every library row with its notes attached, newest-touched first — collected games and games
     * that only have notes.
     */
    private val allEntries: Flow<List<CollectionEntry>> =
        combine(
            collectionDao.observeEntries(),
            collectionDao.observeAllNotes(),
        ) { entities, noteEntities ->
            val notesByGame = noteEntities.groupBy { it.gameId }
            entities.mapNotNull { entity ->
                val game = serializer.decode(entity.payload) ?: return@mapNotNull null
                entity.toDomain(
                    game = game,
                    notes = notesByGame[entity.gameId].orEmpty().map { it.toDomain() },
                )
            }
        }
            .flowOn(workDispatcher)
            // Collection and notes are observed by two screens at once; share one decode pass.
            .conflate()

    /** The collection proper: games the user added, with their notes. */
    val entries: Flow<List<CollectionEntry>> = allEntries.map { list -> list.filter { it.inCollection } }

    /** Every game the user keeps — collected or with notes — whose artwork stays offline. */
    val keptGames: Flow<List<Game>> = allEntries.map { list -> list.map { it.game } }

    /** Every note in the app, joined to its game, for the notes journal — collected or not. */
    val notes: Flow<List<NoteWithGame>> = allEntries.map { list ->
        list.flatMap { entry -> entry.notes.map { NoteWithGame(note = it, game = entry.game) } }
            .sortedByDescending { it.note.updatedAt }
    }.flowOn(workDispatcher)

    val recent: Flow<List<Game>> = recentGamesDao.observe(RECENT_LIMIT)
        .map { rows -> rows.mapNotNull { serializer.decode(it.payload) } }
        .flowOn(workDispatcher)

    fun entry(gameId: String): Flow<CollectionEntry?> =
        combine(
            collectionDao.observeEntry(gameId),
            collectionDao.observeNotes(gameId),
        ) { entity, noteEntities ->
            val game = entity?.payload?.let(serializer::decode) ?: return@combine null
            entity.toDomain(game = game, notes = noteEntities.map { it.toDomain() })
        }.flowOn(workDispatcher)

    fun filtered(filter: CollectionFilter): Flow<List<CollectionEntry>> = entries.map { list ->
        when (filter) {
            CollectionFilter.All -> list
            CollectionFilter.Owned -> list.filter { it.owned }
            CollectionFilter.Playing -> list.filter { it.status == PlayStatus.Playing }
            CollectionFilter.Planned -> list.filter { it.status == PlayStatus.Planned }
            // "Completed" covers both a normal finish and a 100% run.
            CollectionFilter.Completed -> list.filter {
                it.status == PlayStatus.Completed || it.status == PlayStatus.CompletedFully
            }
        }
    }

    suspend fun isInCollection(gameId: String): Boolean = collectionDao.entry(gameId)?.inCollection == true

    /**
     * The library's own copy of a game, from the collection or the recently-opened list.
     *
     * The game cache is trimmed and can be cleared from Settings, but a game the user collected or
     * opened must stay openable, and both tables keep a full snapshot of it.
     */
    suspend fun storedGame(gameId: String): Game? = withContext(workDispatcher) {
        collectionDao.entry(gameId)?.payload?.let(serializer::decode)
            ?: recentGamesDao.snapshot(RECENT_LIMIT)
                .firstOrNull { it.gameId == gameId }
                ?.payload
                ?.let(serializer::decode)
    }

    suspend fun addToCollection(game: Game) = withContext(workDispatcher) {
        val now = clock.now().toEpochMilliseconds()
        val existing = collectionDao.entry(game.id)
        if (existing != null) {
            // A notes-only row: collecting the game keeps the notes and anything the user set.
            if (!existing.inCollection) {
                collectionDao.upsert(
                    existing.copy(
                        payload = serializer.encode(game),
                        inCollection = true,
                        addedAt = now,
                        updatedAt = now,
                    ),
                )
            }
            return@withContext
        }
        collectionDao.upsert(
            CollectionEntry(
                game = game,
                playedOn = game.activePlatform,
                addedAt = now,
                updatedAt = now,
            ).toEntity(serializer),
        )
    }

    /**
     * Takes a game out of the collection. Its notes are the user's writing and stay: when there are
     * any, the row is kept as notes-only instead of deleted, since deleting it cascades to them.
     */
    suspend fun removeFromCollection(gameId: String) = withContext(workDispatcher) {
        val existing = collectionDao.entry(gameId) ?: return@withContext
        if (collectionDao.noteCount(gameId) > 0) {
            collectionDao.upsert(
                existing.copy(
                    inCollection = false,
                    favorite = false,
                    updatedAt = clock.now().toEpochMilliseconds(),
                ),
            )
        } else {
            collectionDao.delete(gameId)
        }
    }

    suspend fun toggleFavorite(game: Game) {
        val existing = collectionDao.entry(game.id)
        if (existing == null || !existing.inCollection) {
            // Favouriting a game the user has not added yet implies adding it.
            addToCollection(game)
            collectionDao.entry(game.id)?.let { fresh ->
                collectionDao.upsert(
                    fresh.copy(favorite = true, updatedAt = clock.now().toEpochMilliseconds()),
                )
            }
            return
        }
        collectionDao.upsert(
            existing.copy(
                favorite = !existing.favorite,
                updatedAt = clock.now().toEpochMilliseconds(),
            ),
        )
    }

    /** The personal fields of a collected game, as one value that edits are applied to. */
    data class EntryFields(
        val status: PlayStatus,
        val format: CopyFormat,
        val playedOn: String,
        val rating: Double?,
        val owned: Boolean,
    )

    private val entryEdits = kotlinx.coroutines.sync.Mutex()

    /**
     * Applies [change] to the stored fields and saves the result, collecting the game if needed.
     *
     * Edits are serialised and each one reads the row fresh, so two quick taps (a status, then a
     * rating) both land instead of the second overwriting the first from a stale copy.
     */
    suspend fun editEntry(game: Game, change: (EntryFields) -> EntryFields) = entryEdits.withLock {
        val existing = withContext(workDispatcher) { collectionDao.entry(game.id) }
            ?.takeIf { it.inCollection }
        val current = EntryFields(
            status = PlayStatus.fromKey(existing?.status),
            format = CopyFormat.fromKey(existing?.format),
            playedOn = existing?.playedOn?.ifEmpty { null } ?: game.activePlatform,
            rating = existing?.rating,
            owned = existing?.owned ?: false,
        )
        val next = change(current)
        saveEntryDetails(game, next.status, next.format, next.playedOn, next.rating, next.owned)
    }

    /** Saves the personal fields from the detail screen's editor. */
    suspend fun saveEntryDetails(
        game: Game,
        status: PlayStatus,
        format: CopyFormat,
        playedOn: String,
        rating: Double?,
        owned: Boolean,
    ) {
        withContext(workDispatcher) {
            val existing = collectionDao.entry(game.id)
            val now = clock.now().toEpochMilliseconds()
            // Saving collection details is collecting the game, notes-only row or none.
            val base = existing?.takeIf { it.inCollection } ?: run {
                addToCollection(game)
                collectionDao.entry(game.id)
            } ?: return@withContext
            collectionDao.upsert(
                base.copy(
                    payload = serializer.encode(game),
                    status = status.storageKey,
                    format = format.storageKey,
                    playedOn = playedOn.trim(),
                    // Ratings are half-point steps in 0..10; anything else is a UI or import bug.
                    rating = rating?.let { (it * 2).toInt().coerceIn(0, 20) / 2.0 },
                    owned = owned,
                    updatedAt = now,
                ),
            )
        }
    }

    suspend fun addNote(game: Game, type: NoteType, title: String, body: String) {
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) return
        val now = clock.now().toEpochMilliseconds()
        // Notes hang off a library row (the FK needs a parent), but writing a note does not put the
        // game in the collection: a game with no row gets a notes-only one.
        if (collectionDao.entry(game.id) == null) {
            collectionDao.upsert(
                CollectionEntry(
                    game = game,
                    playedOn = game.activePlatform,
                    addedAt = now,
                    updatedAt = now,
                    inCollection = false,
                ).toEntity(serializer),
            )
        }
        collectionDao.insertNote(
            Note(
                id = "n$now-${(0..0xFFFF).random().toString(16)}",
                gameId = game.id,
                type = type,
                title = title.trim().ifEmpty { DEFAULT_NOTE_TITLE },
                body = trimmedBody,
                createdAt = now,
                updatedAt = now,
            ).toEntity(),
        )
        touchEntry(game.id, now)
    }

    suspend fun deleteNote(noteId: String) = withContext(workDispatcher) {
        val gameId = collectionDao.noteGameId(noteId)
        collectionDao.deleteNote(noteId)
        // A notes-only row with no notes left has nothing to keep.
        if (gameId != null && collectionDao.noteCount(gameId) == 0) {
            val entry = collectionDao.entry(gameId)
            if (entry != null && !entry.inCollection) collectionDao.delete(gameId)
        }
    }

    /** Records a game as recently viewed, keeping the list bounded. */
    suspend fun rememberRecent(game: Game) = withContext(workDispatcher) {
        recentGamesDao.remember(
            entry = RecentGameEntity(
                gameId = game.id,
                payload = serializer.encode(game),
                viewedAt = clock.now().toEpochMilliseconds(),
            ),
            keep = RECENT_LIMIT,
        )
    }

    /**
     * Brings the library's stored copies of [game] up to date — artwork resolved, a fuller
     * description — without touching the user's own fields or timestamps. Before this, a collection
     * card kept whatever cover the game happened to have at the moment it was added.
     */
    suspend fun refreshSnapshot(game: Game) = withContext(workDispatcher) {
        val payload = serializer.encode(game)
        collectionDao.entry(game.id)?.let { entry ->
            if (entry.payload != payload) collectionDao.upsert(entry.copy(payload = payload))
        }
        recentGamesDao.snapshot(RECENT_LIMIT).firstOrNull { it.gameId == game.id }?.let { recent ->
            if (recent.payload != payload) recentGamesDao.upsert(recent.copy(payload = payload))
        }
    }

    /** Kept and recently opened games whose shelf copy has no cover for the platform it shows. */
    suspend fun gamesWithoutCover(): List<Game> = withContext(workDispatcher) {
        (collectionDao.allEntries().map { it.payload } + recentGamesDao.snapshot(RECENT_LIMIT).map { it.payload })
            .mapNotNull { serializer.decode(it) }
            .filter { it.verifiedCover == null }
            .distinctBy { it.id }
    }

    /**
     * Adds artwork found in the background to the stored copies of a game. Only the artwork is
     * taken from [resolved]: the user may have changed anything else since the lookup began.
     */
    suspend fun adoptArtwork(resolved: Game) = withContext(workDispatcher) {
        fun Game.withFound() = copy(mediaByPlatform = mediaByPlatform + resolved.mediaByPlatform)
        collectionDao.entry(resolved.id)?.let { entry ->
            val game = serializer.decode(entry.payload) ?: return@let
            collectionDao.upsert(entry.copy(payload = serializer.encode(game.withFound())))
        }
        recentGamesDao.snapshot(RECENT_LIMIT).firstOrNull { it.gameId == resolved.id }?.let { recent ->
            val game = serializer.decode(recent.payload) ?: return@let
            recentGamesDao.upsert(recent.copy(payload = serializer.encode(game.withFound())))
        }
    }

    /**
     * Drops resolved artwork from every stored game so it is looked up again. Run once after an
     * update that changes how artwork is matched, so covers picked by the old rules do not linger.
     */
    suspend fun forgetResolvedMedia() = withContext(workDispatcher) {
        collectionDao.allEntries().forEach { entry ->
            val game = serializer.decode(entry.payload) ?: return@forEach
            collectionDao.upsert(entry.copy(payload = serializer.encode(game.copy(mediaByPlatform = emptyMap()))))
        }
        recentGamesDao.snapshot(RECENT_LIMIT).forEach { recent ->
            val game = serializer.decode(recent.payload) ?: return@forEach
            recentGamesDao.upsert(recent.copy(payload = serializer.encode(game.copy(mediaByPlatform = emptyMap()))))
        }
    }

    /**
     * Forgets only the "no cover found" verdicts stored with kept games, so the next view looks
     * again with the current sources. Covers that were found are left alone.
     */
    suspend fun forgetMissingArtwork() = withContext(workDispatcher) {
        fun Game.withoutMisses() = copy(mediaByPlatform = mediaByPlatform.filterValues { it.boxArt != null })
        collectionDao.allEntries().forEach { entry ->
            val game = serializer.decode(entry.payload) ?: return@forEach
            val cleaned = game.withoutMisses()
            if (cleaned != game) collectionDao.upsert(entry.copy(payload = serializer.encode(cleaned)))
        }
        recentGamesDao.snapshot(RECENT_LIMIT).forEach { recent ->
            val game = serializer.decode(recent.payload) ?: return@forEach
            val cleaned = game.withoutMisses()
            if (cleaned != game) recentGamesDao.upsert(recent.copy(payload = serializer.encode(cleaned)))
        }
    }

    /** Wipes collection, notes and history — the destructive settings action. */
    suspend fun clearPersonalData() {
        collectionDao.clearNotes()
        collectionDao.clear()
        recentGamesDao.clear()
    }

    private suspend fun touchEntry(gameId: String, timestamp: Long) {
        collectionDao.entry(gameId)?.let { collectionDao.upsert(it.copy(updatedAt = timestamp)) }
    }

    private companion object {
        const val RECENT_LIMIT = 12
        const val DEFAULT_NOTE_TITLE = "Нотатка"
    }
}
