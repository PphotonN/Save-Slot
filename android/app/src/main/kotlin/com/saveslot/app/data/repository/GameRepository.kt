package com.saveslot.app.data.repository

import com.saveslot.app.core.coroutines.suspendRunCatching
import com.saveslot.app.core.net.asString
import com.saveslot.app.core.net.get
import com.saveslot.app.core.text.GameTitles
import com.saveslot.app.core.text.cleanTitleForMedia
import com.saveslot.app.core.text.filenameFromUrl
import com.saveslot.app.core.text.normalizeLoose
import com.saveslot.app.data.local.CachedGameEntity
import com.saveslot.app.data.local.GameCacheDao
import com.saveslot.app.data.local.GameSerializer
import com.saveslot.app.data.local.QueryCacheDao
import com.saveslot.app.data.local.QueryCacheEntity
import com.saveslot.app.data.remote.SourceStatusTracker
import com.saveslot.app.data.remote.media.MediaResolver
import com.saveslot.app.data.remote.wikidata.WikidataDataSource
import com.saveslot.app.data.remote.wikidata.WikidataHit
import com.saveslot.app.data.remote.wikipedia.WikipediaDataSource
import com.saveslot.app.domain.model.DataSource
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.MediaRecord
import com.saveslot.app.domain.model.SearchFilters
import com.saveslot.app.domain.model.SourceStatus
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonElement
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Search, discovery and artwork for games, backed by a local cache.
 *
 * Every result is written through to the cache, and searches record which ids they produced, so a
 * repeated query — or a launch with no connectivity — is answered locally. Media resolution is
 * separate from metadata: a game appears as soon as Wikidata answers, and its cover fills in when
 * the artwork chain finishes.
 */
class GameRepository(
    private val wikidata: WikidataDataSource,
    private val wikipedia: WikipediaDataSource,
    private val mediaResolver: MediaResolver,
    private val gameCacheDao: GameCacheDao,
    private val queryCacheDao: QueryCacheDao,
    private val serializer: GameSerializer,
    private val statusTracker: SourceStatusTracker,
    private val clock: Clock = Clock.System,
    /** Store-page description (Steam), the last resort for games without a usable article. */
    private val storeDescription: (suspend (Game) -> String?)? = null,
) {

    /** Guards against two screens resolving the same game's artwork at once. */
    private val mediaLocks = mutableMapOf<String, Mutex>()
    private val mediaLocksGuard = Mutex()

    /** Caps concurrent artwork resolution so scrolling a rail cannot open dozens of sockets. */
    private val mediaPermits = Semaphore(MEDIA_CONCURRENCY)

    val cacheSizeBytes: Flow<Long> = gameCacheDao.approximateBytes().map { it ?: 0L }

    val lastUpdate: Flow<Long> = gameCacheDao.lastUpdate().map { it ?: 0L }

    // --- Search ---------------------------------------------------------------------------------

    /**
     * Full search: Wikidata entity search in both languages, with Wikipedia article search as a
     * backstop when Wikidata's own index is thin for the term.
     *
     * @param lightweight trims the Wikipedia enrichment to a short extract, used for rails where
     *   the long description would never be read.
     *
     * Runs on a worker thread: matching, ranking and parsing are CPU work.
     */
    suspend fun search(
        query: String,
        limit: Int = 18,
        useCache: Boolean = true,
        lightweight: Boolean = false,
    ): List<Game> =
        withContext(Dispatchers.Default) { searchOnWorker(query = query, limit = limit, useCache = useCache, lightweight = lightweight) }

    /** Runs on a worker thread: matching, ranking and parsing are CPU work, never for the main thread. */
    suspend fun searchByFilters(filters: SearchFilters, limit: Int = 28): List<Game> =
        withContext(Dispatchers.Default) { searchByFiltersOnWorker(filters = filters, limit = limit) }

    /** Runs on a worker thread: matching, ranking and parsing are CPU work, never for the main thread. */
    suspend fun resolveMedia(
        game: Game,
        platform: String = game.activePlatform,
        includeScreenshots: Boolean = false,
    ): Game =
        withContext(Dispatchers.Default) { resolveMediaOnWorker(game = game, platform = platform, includeScreenshots = includeScreenshots) }

    /** Runs on a worker thread: matching, ranking and parsing are CPU work, never for the main thread. */
    suspend fun repairTitle(game: Game): Game =
        withContext(Dispatchers.Default) { repairTitleOnWorker(game = game) }

    /** Runs on a worker thread: matching, ranking and parsing are CPU work, never for the main thread. */
    suspend fun loadFullDescription(game: Game): Game? =
        withContext(Dispatchers.Default) { loadFullDescriptionOnWorker(game = game) }

    private suspend fun searchOnWorker(
        query: String,
        limit: Int = 18,
        useCache: Boolean = true,
        lightweight: Boolean = false,
    ): List<Game> {
        val normalized = query.trim().lowercase()
        if (normalized.isEmpty()) return emptyList()

        // The limit is part of the key: discovery looks seed titles up with a limit of 3, and
        // reusing that entry made a full search for the same title return just those 3 games.
        val queryKey = "$normalized#$limit"
        if (useCache) {
            cachedResults(queryKey, limit)?.let { return it }
        }

        statusTracker.set(DataSource.Wikidata, SourceStatus.Loading)
        var fullTextRank: Map<String, Int> = emptyMap()
        val candidates = try {
            coroutineScope {
                val uk = async { suspendRunCatching { wikidata.search(query, "uk", minOf(limit + 6, 30)) } }
                val en = async { suspendRunCatching { wikidata.search(query, "en", minOf(limit + 6, 30)) } }
                val fullText = async { suspendRunCatching { wikidata.searchGames(query, FULL_TEXT_LIMIT) } }
                val results = listOf(uk.await(), en.await(), fullText.await())
                // One source failing is tolerated; all failing means Wikidata is unreachable,
                // which must surface as an error rather than as "no games found".
                if (results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
                val prefix = (results[0].getOrDefault(emptyList()) + results[1].getOrDefault(emptyList()))
                    .distinctBy { it.id }
                val text = results[2].getOrDefault(emptyList())
                fullTextRank = text.withIndex().associate { (index, hit) -> hit.id to index }
                // Interleaved, so the 50-entity hydration cap never cuts one source off entirely.
                interleave(text, prefix).distinctBy { it.id }
            }.also { statusTracker.set(DataSource.Wikidata, SourceStatus.Online) }
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            // The caller moved on (a newer query, a closed screen); the source is not at fault.
            throw cancellation
        } catch (error: Throwable) {
            statusTracker.set(DataSource.Wikidata, SourceStatus.Error)
            throw error
        }

        val withFallback = if (candidates.size < MIN_CANDIDATES_BEFORE_FALLBACK) {
            val extra = coroutineScope {
                listOf("uk", "en").map { language ->
                    async { suspendRunCatching { wikipedia.searchGames(query, language) }.getOrDefault(emptyList()) }
                }.awaitAll().flatten()
            }
            (candidates + extra).distinctBy { it.id }
        } else {
            candidates
        }

        val games = hydrate(withFallback, limit, lightweight)
        val ranked = mergeWithCache(rankAndDedupe(games, query, fullTextRank).take(limit))
        cacheGames(ranked)
        rememberQuery(queryKey, ranked)
        return ranked
    }

    /** Filter-only browsing, via SPARQL, for when the user picks a platform/genre with no query. */
    private suspend fun searchByFiltersOnWorker(filters: SearchFilters, limit: Int = 28): List<Game> {
        val normalized = filters.normalized()
        val (platformId, genreId) = coroutineScope {
            val platform = async {
                normalized.platform.takeIf { it.isNotEmpty() }?.let {
                    suspendRunCatching {
                        wikidata.resolveFilterEntityId(it, WikidataDataSource.FilterKind.Platform)
                    }.getOrNull()
                }
            }
            val genre = async {
                normalized.genre.takeIf { it.isNotEmpty() }?.let {
                    suspendRunCatching {
                        wikidata.resolveFilterEntityId(it, WikidataDataSource.FilterKind.Genre)
                    }.getOrNull()
                }
            }
            platform.await() to genre.await()
        }

        val ids = wikidata.idsByFilters(normalized, platformId, genreId, limit)
        if (ids.isEmpty()) {
            // No SPARQL matches: fall back to a text search built from the filter labels, which
            // still surfaces something useful when an entity id could not be resolved.
            val fallbackQuery = listOfNotNull(
                normalized.platform.takeIf { it.isNotEmpty() },
                normalized.genre.takeIf { it.isNotEmpty() },
                "video game",
            ).joinToString(" ")
            return search(fallbackQuery, limit, useCache = true, lightweight = true)
        }

        val hits = ids.map { WikidataHit(id = it, label = null, description = null) }
        val games = mergeWithCache(hydrate(hits, limit, lightweight = true))
        cacheGames(games)
        return games
    }

    /**
     * Turns search hits into games: fetch entities, resolve referenced labels, filter out non-games,
     * then enrich with Wikipedia prose.
     */
    private suspend fun hydrate(
        hits: List<WikidataHit>,
        limit: Int,
        lightweight: Boolean,
    ): List<Game> {
        val ids = hits.map { it.id }.filter { ENTITY_ID.matches(it) }.take(50)
        if (ids.isEmpty()) return emptyList()

        val entities = wikidata.entities(ids)
        val hitsById = hits.associateBy { it.id }

        // Classifying and mapping entities is regex-heavy over up to 50 documents. Repositories are
        // called from viewModelScope, which is the main thread, so the CPU work is moved explicitly
        // rather than inheriting the caller's dispatcher.
        val gameEntities = withContext(Dispatchers.Default) {
            entities.values.filter { WikidataDataSource.isLikelyGame(it, hitsById[it.entityId()]) }
        }
        if (gameEntities.isEmpty()) return emptyList()

        // Platforms, genres, studios and series are referenced by id; resolve them in one batch.
        val dependencyIds = withContext(Dispatchers.Default) {
            gameEntities.flatMap { entity ->
                LABEL_PROPERTIES.flatMap { WikidataDataSource.claimEntityIds(entity, it) }
            }.distinct()
        }
        val labels = wikidata.labels(dependencyIds)

        val games = withContext(Dispatchers.Default) {
            gameEntities.mapNotNull { entity ->
                WikidataDataSource.toGame(entity, labels, hitsById[entity.entityId()])
            }.take(limit)
        }

        return enrichAll(games, lightweight)
    }

    /** Adds the article extract and, if the entity had no image, the article's lead image. */
    private suspend fun enrichAll(games: List<Game>, lightweight: Boolean): List<Game> =
        coroutineScope {
            val permits = Semaphore(ENRICH_CONCURRENCY)
            games.map { game ->
                async { permits.withPermit { enrich(game, lightweight) } }
            }.awaitAll()
        }

    private suspend fun enrich(game: Game, lightweight: Boolean): Game {
        val language = when {
            game.ukWikiTitle != null -> "uk"
            game.enWikiTitle != null -> "en"
            else -> return game
        }
        val title = game.wikiTitles[language] ?: return game
        val summary = wikipedia.articleSummary(title, language, lightweight) ?: return game
        var enriched = game
        // Only replace the Wikidata one-liner when the article actually says more.
        summary.extract?.let { extract ->
            if (extract.length > game.description.length) enriched = enriched.copy(description = extract)
        }
        if (enriched.provisionalCover == null) {
            summary.thumbnailUrl?.let { url ->
                enriched = enriched.copy(
                    provisionalCover = url,
                    provisionalCoverFilename = filenameFromUrl(url),
                )
                statusTracker.set(DataSource.Wikimedia, SourceStatus.Online)
            }
        }
        return enriched
    }

    // --- Artwork --------------------------------------------------------------------------------

    /**
     * Resolves and caches artwork for one platform of a game.
     *
     * A negative result is remembered with a timestamp rather than permanently, because artwork
     * misses are usually a slow provider rather than a genuine absence; after
     * [NEGATIVE_RETRY_MILLIS] the chain is allowed to try again.
     *
     * @param includeScreenshots screenshots cost several more requests, so rails skip them and only
     *   the detail screen asks for them.
     */
    private suspend fun resolveMediaOnWorker(
        game: Game,
        platform: String = game.activePlatform,
        includeScreenshots: Boolean = false,
    ): Game {
        val lockKey = "${game.id}|$platform"
        val mutex = mediaLocksGuard.withLock { mediaLocks.getOrPut(lockKey) { Mutex() } }

        return mutex.withLock {
            val cached = loadCached(game.id) ?: game
            var record = cached.mediaFor(platform)
            val now = clock.now().toEpochMilliseconds()

            val retryBoxArt = record.boxArt == null &&
                (record.boxArtCheckedAt == 0L || now - record.boxArtCheckedAt > NEGATIVE_RETRY_MILLIS)
            if (!record.boxArtResolved || retryBoxArt) {
                val resolved = mediaPermits.withPermit {
                    suspendRunCatching {
                        mediaResolver.resolveBoxArt(game, platform, patient = includeScreenshots)
                    }.getOrNull()
                }
                record = record.copy(
                    platform = platform,
                    boxArt = resolved?.value,
                    boxArtSource = resolved?.source,
                    boxArtResolved = true,
                    boxArtCheckedAt = now,
                )
            }

            val retryScreens = record.screenshots.isEmpty() &&
                (record.screenshotsCheckedAt == 0L || now - record.screenshotsCheckedAt > NEGATIVE_RETRY_MILLIS)
            if (includeScreenshots && (!record.screenshotsResolved || retryScreens)) {
                val resolved = mediaPermits.withPermit {
                    suspendRunCatching { mediaResolver.resolveScreenshots(game, platform) }.getOrNull()
                }
                record = record.copy(
                    screenshots = resolved?.value.orEmpty().distinct().take(MAX_SCREENSHOTS),
                    screenshotSource = resolved?.source,
                    screenshotsResolved = true,
                    screenshotsCheckedAt = now,
                )
            }

            // Merge onto the freshest stored copy so a concurrent write for another platform,
            // or a metadata refresh, is not overwritten by this one.
            val updated = mergeMedia(base = cached, incoming = game, platform = platform, record = record)
            cacheGames(listOf(updated))
            updated
        }
    }

    private fun mergeMedia(
        base: Game,
        incoming: Game,
        platform: String,
        record: MediaRecord,
    ): Game {
        val merged = incoming.copy(mediaByPlatform = base.mediaByPlatform + incoming.mediaByPlatform)
        return merged.withMedia(platform, record)
    }

    // --- Titles ---------------------------------------------------------------------------------

    /**
     * Re-fetches the name of a game whose stored title is still a placeholder.
     *
     * Wikidata items occasionally have no label in either language at the moment they are first
     * seen; this gives cached rows a chance to heal instead of showing an entity id forever.
     */
    private suspend fun repairTitleOnWorker(game: Game): Game {
        if (!GameTitles.needsRepair(game.title) || !ENTITY_ID.matches(game.id)) return game
        val entity = suspendRunCatching { wikidata.entities(listOf(game.id)) }.getOrNull()?.get(game.id)
            ?: return game
        val title = WikidataDataSource.resolveTitle(entity, null)
        if (title.isEmpty()) return game
        val repaired = game.copy(
            title = title,
            originalTitle = if (GameTitles.isInvalid(game.originalTitle)) title else game.originalTitle,
        )
        cacheGames(listOf(repaired))
        return repaired
    }

    // --- Cache ----------------------------------------------------------------------------------

    suspend fun loadCached(gameId: String): Game? = withContext(Dispatchers.Default) {
        gameCacheDao.byId(gameId)?.payload?.let(serializer::decode)
    }

    /** Cached games, used to keep discovery populated when the network is unavailable. */
    suspend fun cachedPool(limit: Int = 180): List<Game> = withContext(Dispatchers.Default) {
        gameCacheDao.recentlyCached(limit).mapNotNull { serializer.decode(it.payload) }
    }

    suspend fun cacheGames(games: List<Game>) {
        if (games.isEmpty()) return
        // Called once per resolved cover while a rail is filling in, so serialising a batch of
        // game documents must never land on the caller's thread.
        withContext(Dispatchers.Default) {
            val now = clock.now().toEpochMilliseconds()
            val rows = games.map { CachedGameEntity(it.id, serializer.encode(it), now) }
            gameCacheDao.upsert(rows)
            gameCacheDao.trimTo(MAX_CACHED_GAMES)
        }
    }

    /**
     * Fetches the full article lead for a game first stored from a rail, where only a short
     * extract is requested. Returns the updated game, or null when nothing longer is available.
     */
    private suspend fun loadFullDescriptionOnWorker(game: Game): Game? {
        val truncated = game.description.trimEnd().let { it.endsWith("...") || it.endsWith("…") }
        // Long enough and complete: nothing to fetch. Descriptions cached before the whole lead
        // was requested end in "..." and are fetched again.
        if (game.description.length >= FULL_DESCRIPTION_THRESHOLD && !truncated) return null
        val extract = bestDescription(game) ?: return null
        if (extract.length <= game.description.length) return null
        // Re-read so a cover resolved meanwhile is not overwritten by the copy passed in.
        val current = loadCached(game.id) ?: game
        val updated = current.copy(description = extract)
        cacheGames(listOf(updated))
        return updated
    }

    /** Stores a description translation with the cached game, keeping whatever else it has. */
    suspend fun saveTranslation(game: Game, translation: String): Game {
        val current = loadCached(game.id) ?: game
        val updated = current.copy(
            description = game.description,
            translatedDescription = translation,
            translatedDescriptionOf = game.description.hashCode(),
        )
        cacheGames(listOf(updated))
        return updated
    }

    /**
     * The fullest description available, preferring Ukrainian.
     *
     * The Ukrainian article wins unless it is a stub; then the longer of the two languages does,
     * since two sentences in Ukrainian tell the user less than a full English lead. With no article
     * worth reading in either, a PC game falls back to its store description.
     */
    private suspend fun bestDescription(game: Game): String? {
        val uk = game.ukWikiTitle?.let {
            wikipedia.articleSummary(it, "uk", lightweight = false)?.extract
        }.orEmpty()
        if (uk.length >= UK_STUB_LENGTH) return uk
        val en = game.enWikiTitle?.let {
            wikipedia.articleSummary(it, "en", lightweight = false)?.extract
        }.orEmpty()
        val wiki = if (en.length > uk.length * 2) en else uk.ifEmpty { en }
        if (wiki.length >= STORE_FALLBACK_BELOW) return wiki
        val store = storeDescription?.let { fetch -> suspendRunCatching { fetch(game) }.getOrNull() }.orEmpty()
        return listOf(wiki, store).maxBy { it.length }.takeIf { it.isNotBlank() }
    }

    /**
     * Folds what is already known about each game into a freshly fetched copy.
     *
     * A search hit carries only Wikidata facts and a short extract. Writing it over the cached
     * record discarded artwork that had already been resolved, the platform the user picked, and —
     * for games first seen on the discovery rail — replaced the full description with the short one.
     */
    private suspend fun mergeWithCache(games: List<Game>): List<Game> {
        if (games.isEmpty()) return games
        val existing = gameCacheDao.byIds(games.map { it.id })
        if (existing.isEmpty()) return games
        return withContext(Dispatchers.Default) {
            val byId = existing.mapNotNull { serializer.decode(it.payload) }.associateBy { it.id }
            games.map { fresh -> byId[fresh.id]?.let { mergeGame(cached = it, fresh = fresh) } ?: fresh }
        }
    }

    suspend fun clearCache() {
        gameCacheDao.clear()
        queryCacheDao.clear()
    }

    private suspend fun cachedResults(normalizedQuery: String, limit: Int): List<Game>? =
        withContext(Dispatchers.Default) {
            val entry = queryCacheDao.byQuery(normalizedQuery) ?: return@withContext null
            val age = clock.now().toEpochMilliseconds() - entry.createdAt
            if (age > QUERY_CACHE_TTL_MILLIS) return@withContext null
            val ids = entry.gameIds.split(ID_SEPARATOR).filter { it.isNotEmpty() }
            if (ids.isEmpty()) return@withContext null
            val byId = gameCacheDao.byIds(ids)
                .mapNotNull { serializer.decode(it.payload) }
                .associateBy { it.id }
            // Preserve the ranking the search produced rather than the database's row order.
            val ordered = ids.mapNotNull { byId[it] }
            ordered.takeIf { it.isNotEmpty() }?.take(limit)
        }

    private suspend fun rememberQuery(normalizedQuery: String, games: List<Game>) {
        queryCacheDao.upsert(
            QueryCacheEntity(
                query = normalizedQuery,
                gameIds = games.joinToString(ID_SEPARATOR) { it.id },
                createdAt = clock.now().toEpochMilliseconds(),
            ),
        )
        queryCacheDao.trimTo(MAX_CACHED_QUERIES)
    }

    // --- Ranking --------------------------------------------------------------------------------

    /**
     * Collapses re-releases of the same game and orders by how well each matches the query.
     *
     * Wikidata often holds separate items per region or per platform for the same game; keying on
     * normalised title plus year merges them while keeping genuinely different entries apart.
     */
    /**
     * @param fullTextRank each game's position in Wikidata's full-text results, if it was there:
     *   among titles that match the query equally well, the better-known game comes first.
     */
    suspend fun rankAndDedupe(
        games: List<Game>,
        query: String,
        fullTextRank: Map<String, Int> = emptyMap(),
    ): List<Game> =
        withContext(Dispatchers.Default) {
            fun score(game: Game) = relevance(game, query) +
                (fullTextRank[game.id]?.let { (FULL_TEXT_BONUS - it * 2).coerceAtLeast(0) } ?: 0)
            val best = LinkedHashMap<String, Game>()
            for (game in games) {
                val key = "${normalizeLoose(cleanTitleForMedia(game.originalTitle.ifEmpty { game.title }))}|${game.year ?: ""}"
                val current = best[key]
                if (current == null || score(game) > score(current)) {
                    best[key] = game
                }
            }
            best.values.sortedByDescending { score(it) }
        }

    private fun <T> interleave(first: List<T>, second: List<T>): List<T> = buildList {
        for (index in 0 until maxOf(first.size, second.size)) {
            first.getOrNull(index)?.let(::add)
            second.getOrNull(index)?.let(::add)
        }
    }

    private fun relevance(game: Game, query: String): Int {
        val target = normalizeLoose(cleanTitleForMedia(query))
        val title = normalizeLoose(cleanTitleForMedia(game.title))
        val original = normalizeLoose(cleanTitleForMedia(game.originalTitle))
        var score = 0
        if (title == target) score += 120
        if (original == target) score += 115
        if (title.startsWith(target) || original.startsWith(target)) score += 60
        if (title.contains(target) || original.contains(target)) score += 35
        val tokens = target.split(' ').filter { it.length > 2 }
        val haystack = "$title $original"
        score += tokens.count { haystack.contains(it) } * 12
        // Small nudges toward records that are actually complete enough to display well.
        if (game.platforms.isNotEmpty()) score += 4
        if (game.year != null) score += 2
        if (game.verifiedCover != null) score += 3
        return score
    }

    internal companion object {
        /** See [mergeWithCache]. Facts come from [fresh]; what was learned later comes from [cached]. */
        fun mergeGame(cached: Game, fresh: Game): Game {
            val media = (cached.mediaByPlatform.keys + fresh.mediaByPlatform.keys).associateWith { key ->
                val old = cached.mediaByPlatform[key]
                val new = fresh.mediaByPlatform[key]
                when {
                    old == null -> new!!
                    new == null -> old
                    new.lastCheckedAt >= old.lastCheckedAt -> new
                    else -> old
                }
            }
            return fresh.copy(
                description = if (cached.description.length > fresh.description.length) {
                    cached.description
                } else {
                    fresh.description
                },
                provisionalCover = fresh.provisionalCover ?: cached.provisionalCover,
                provisionalCoverFilename = if (fresh.provisionalCover != null) {
                    fresh.provisionalCoverFilename
                } else {
                    cached.provisionalCoverFilename
                },
                translatedDescription = fresh.translatedDescription.ifBlank { cached.translatedDescription },
                translatedDescriptionOf = if (fresh.translatedDescription.isNotBlank()) {
                    fresh.translatedDescriptionOf
                } else {
                    cached.translatedDescriptionOf
                },
                selectedPlatform = cached.selectedPlatform
                    .takeIf { it.isNotEmpty() && it in fresh.platforms }
                    ?: fresh.selectedPlatform,
                mediaByPlatform = media,
            )
        }

        private val MediaRecord.lastCheckedAt: Long
            get() = maxOf(boxArtCheckedAt, screenshotsCheckedAt)

        /** A Ukrainian lead shorter than this is a stub; the English one is consulted too. */
        const val UK_STUB_LENGTH = 300

        /** Full-text hits asked for alongside the prefix search. */
        const val FULL_TEXT_LIMIT = 24

        /**
         * Bonus for the top full-text hit, shrinking by 2 per place. Below an exact title match
         * (120) so "Fez" still finds Fez first, but enough to order the many equal "contains the
         * word" matches by how well-known they are.
         */
        const val FULL_TEXT_BONUS = 40

        /** Below this, no article says enough and the store description is tried. */
        const val STORE_FALLBACK_BELOW = 200

        /** Rails request 700 characters; anything shorter than this may be a truncated lead. */
        const val FULL_DESCRIPTION_THRESHOLD = 760

        const val MEDIA_CONCURRENCY = 3
        const val ENRICH_CONCURRENCY = 4
        const val MAX_CACHED_GAMES = 180
        const val MAX_CACHED_QUERIES = 50
        const val MAX_SCREENSHOTS = 8
        const val MIN_CANDIDATES_BEFORE_FALLBACK = 4
        const val ID_SEPARATOR = ","

        /** Cached search results stay usable for two weeks; game facts rarely change faster. */
        const val QUERY_CACHE_TTL_MILLIS = 14L * 24 * 60 * 60 * 1000

        /** How long a failed artwork lookup is trusted before the chain retries it. */
        const val NEGATIVE_RETRY_MILLIS = 90L * 1000

        val ENTITY_ID = Regex("^Q\\d+$", RegexOption.IGNORE_CASE)

        /** Claims whose values are entity references needing a label lookup. */
        val LABEL_PROPERTIES = listOf("P400", "P136", "P178", "P123", "P179")
    }
}

private fun JsonElement.entityId(): String = this["id"].asString.orEmpty()
