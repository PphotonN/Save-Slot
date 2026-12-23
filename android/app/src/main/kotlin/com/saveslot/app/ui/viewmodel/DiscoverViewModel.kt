package com.saveslot.app.ui.viewmodel

import com.saveslot.app.ui.util.gamesCount
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import com.saveslot.app.domain.model.PlayStatus
import com.saveslot.app.data.local.DiscoverSnapshot
import com.saveslot.app.core.coroutines.suspendRunCatching
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.saveslot.app.data.repository.GameRepository
import com.saveslot.app.data.repository.LibraryRepository
import com.saveslot.app.data.repository.TaxonomyRepository
import com.saveslot.app.domain.discover.DiscoverSession
import com.saveslot.app.domain.model.Game
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LibraryStats(
    val collected: Int = 0,
    val playing: Int = 0,
    val backlog: Int = 0,
    val finished: Int = 0,
    val notes: Int = 0,
)

data class DiscoverUiState(
    val games: List<Game> = emptyList(),
    val isLoading: Boolean = false,
    val status: String = "",
)

/**
 * Drives the discovery rail.
 *
 * Metadata and artwork are deliberately loaded in two passes: games appear as soon as Wikidata
 * answers, then each cover is resolved in the background and merged in. Waiting for artwork before
 * showing anything would make the rail feel broken on a slow connection, since box art can take
 * several provider attempts.
 */
@OptIn(FlowPreview::class)
class DiscoverViewModel(
    private val gameRepository: GameRepository,
    private val libraryRepository: LibraryRepository,
    private val taxonomyRepository: TaxonomyRepository,
    private val snapshot: DiscoverSnapshot? = null,
) : ViewModel() {

    /** Collection games on the "playing" shelves: the home screen's first row. */
    val playing: StateFlow<List<Game>> = libraryRepository.entries
        .map { entries ->
            entries.filter { it.status == PlayStatus.Playing || it.status == PlayStatus.Replaying }
                .sortedByDescending { it.updatedAt }
                .map { it.game }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    private val pickSeed = kotlin.random.Random.nextInt(0, 1_000)
    private val backlogRoll = MutableStateFlow(0)

    /** One game from the backlog, offered as "what next"; another one on request. */
    val backlogPick: StateFlow<Game?> = combine(libraryRepository.entries, backlogRoll) { entries, roll ->
        val backlog = entries.filter { it.status == PlayStatus.Planned }
        if (backlog.isEmpty()) null else backlog[Math.floorMod(pickSeed + roll, backlog.size)].game
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    /** Headline numbers for the archive strip. */
    val stats: StateFlow<LibraryStats> = combine(libraryRepository.entries, libraryRepository.notes) { entries, notes ->
        LibraryStats(
            collected = entries.size,
            playing = entries.count { it.status == PlayStatus.Playing || it.status == PlayStatus.Replaying },
            backlog = entries.count { it.status == PlayStatus.Planned },
            finished = entries.count { it.status == PlayStatus.Completed || it.status == PlayStatus.CompletedFully },
            notes = notes.size,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), LibraryStats())


    fun rerollBacklogPick() {
        backlogRoll.value++
    }

    private val _uiState = MutableStateFlow(DiscoverUiState())
    val uiState: StateFlow<DiscoverUiState> = _uiState.asStateFlow()

    val recent: StateFlow<List<Game>> = libraryRepository.recent.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = emptyList(),
    )

    private var session = newSession()

    /**
     * Parent of everything one selection starts — page loads and cover lookups alike — so a refresh
     * stops all of it. Without it, covers still resolving for the previous selection kept the
     * network busy, and a page load that outlived its session appended to the new rail.
     */
    private var sessionJob: Job = newSessionJob()

    /** Covers resolved but not yet published to the rail. */
    private val pendingArtwork = mutableMapOf<String, Game>()

    private val artworkRefreshes = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    init {
        viewModelScope.launch {
            artworkRefreshes.debounce(ARTWORK_REFRESH_MILLIS).collect { applyPendingArtwork() }
        }
        refresh(initial = true)
    }

    /**
     * Starts a fresh selection. On the first one the shelf opens with the games found last time,
     * so there is something to browse at once, and new finds are appended behind them.
     */
    fun refresh(initial: Boolean = false) {
        sessionJob.cancel()
        sessionJob = newSessionJob()
        synchronized(pendingArtwork) { pendingArtwork.clear() }
        session = newSession()
        _uiState.value = DiscoverUiState(
            isLoading = true,
            status = if (initial) "Підготовка каталогу…" else "Завантаження випадкових ігор…",
        )
        viewModelScope.launch(sessionJob) {
            val remembered = if (initial) snapshot?.load().orEmpty() else emptyList()
            if (remembered.isNotEmpty()) {
                _uiState.update { it.copy(games = remembered, status = "${gamesCount(remembered.size)} у добірці") }
                session.excludeAll(remembered.map { it.id })
                remembered.forEach { resolveArtwork(it) }
            }
            // Games the user already opened are poor suggestions; skip them this session.
            val alreadySeen = suspendRunCatching { libraryRepository.recent.first().map { it.id } }
                .getOrDefault(emptyList())
            session.excludeAll(alreadySeen)
            loadBatch(targetCount = if (remembered.isEmpty()) INITIAL_BATCH else NEXT_BATCH)
        }
    }

    private var snapshotJob: Job? = null

    /** Keeps the newest finds with covers for the next launch, a moment after the shelf settles. */
    private fun scheduleSnapshot() {
        val store = snapshot ?: return
        snapshotJob?.cancel()
        snapshotJob = viewModelScope.launch {
            delay(SNAPSHOT_DELAY_MILLIS)
            val keep = _uiState.value.games.filter { it.verifiedCover != null }.takeLast(SNAPSHOT_SIZE)
            if (keep.size >= MIN_SNAPSHOT_SIZE) store.save(keep)
        }
    }

    /** Called as the rail nears its end. */
    fun loadMore() {
        if (_uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch(sessionJob) {
            loadBatch(targetCount = NEXT_BATCH)
        }
    }

    private suspend fun loadBatch(targetCount: Int) {
        // Each group of games is published as soon as it is found: waiting for the whole batch
        // left the first launch on a spinner for half a minute on a slow connection.
        suspendRunCatching {
            session.loadMore(targetCount) { fresh ->
                _uiState.update { current ->
                    val games = current.games + fresh
                    current.copy(games = games, status = "${gamesCount(games.size)} у добірці")
                }
                fresh.forEach { resolveArtwork(it) }
            }
        }
        _uiState.update { current ->
            current.copy(
                isLoading = false,
                status = when {
                    current.games.isEmpty() ->
                        "Не вдалося завантажити добірку. Перевір підключення або повтори спробу."
                    else -> "${gamesCount(current.games.size)} у добірці"
                },
            )
        }
    }

    /**
     * Resolves one game's cover and merges the result into the rail.
     *
     * Each game gets its own coroutine so a single slow provider chain does not stall the others;
     * concurrency is bounded inside the repository.
     *
     * Results are staged in [pendingArtwork] and applied in batches: a page of eight covers finishing
     * at once would otherwise publish eight new list instances, each rebuilding the rail's state.
     */
    private fun resolveArtwork(game: Game) {
        viewModelScope.launch(sessionJob) {
            val resolved = suspendRunCatching { gameRepository.resolveMedia(game) }.getOrNull() ?: return@launch
            synchronized(pendingArtwork) { pendingArtwork[resolved.id] = resolved }
            artworkRefreshes.tryEmit(Unit)
        }
    }

    private fun applyPendingArtwork() {
        val resolved = synchronized(pendingArtwork) {
            if (pendingArtwork.isEmpty()) return
            pendingArtwork.toMap().also { pendingArtwork.clear() }
        }
        _uiState.update { current ->
            current.copy(games = current.games.map { resolved[it.id] ?: it })
        }
        scheduleSnapshot()
    }

    private fun newSessionJob(): Job = SupervisorJob(viewModelScope.coroutineContext[Job])

    private fun newSession() = DiscoverSession(
        gameRepository = gameRepository,
        taxonomyRepository = taxonomyRepository,
    )

    private companion object {
        const val INITIAL_BATCH = 8
        const val SNAPSHOT_SIZE = 12
        const val MIN_SNAPSHOT_SIZE = 4
        const val SNAPSHOT_DELAY_MILLIS = 1_500L
        const val NEXT_BATCH = 6
        const val STOP_TIMEOUT_MILLIS = 5_000L

        /** Short enough that covers still appear promptly, long enough to batch a burst. */
        const val ARTWORK_REFRESH_MILLIS = 120L
    }
}
