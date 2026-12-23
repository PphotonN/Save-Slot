package com.saveslot.app.ui.viewmodel

import com.saveslot.app.core.coroutines.suspendRunCatching
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.saveslot.app.data.repository.GameRepository
import com.saveslot.app.data.repository.LibraryRepository
import com.saveslot.app.domain.model.CollectionEntry
import com.saveslot.app.domain.model.CopyFormat
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.Trailer
import com.saveslot.app.data.repository.TrailerRepository
import com.saveslot.app.core.translate.DescriptionTranslator
import com.saveslot.app.domain.model.NoteType
import com.saveslot.app.domain.model.PlayStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class DetailUiState(
    val game: Game? = null,
    val entry: CollectionEntry? = null,
    val isLoading: Boolean = true,
    val coverStatus: CoverStatus = CoverStatus.Searching,
    val screenshotsLoading: Boolean = false,
    val screenshotStatus: String = "",
    val message: String? = null,
    val trailers: List<Trailer> = emptyList(),
    val trailersLoading: Boolean = false,
    val translating: Boolean = false,
    val showTranslation: Boolean = false,
) {
    val isInCollection: Boolean get() = entry?.inCollection == true
}

enum class CoverStatus {
    Searching,
    Ready,
    Missing,
}

/**
 * One game's page: facts, artwork, the user's own entry, and notes.
 *
 * Screenshots are only fetched here — never for cards — because they cost several extra requests
 * per platform and are the one place they are actually shown.
 */
class DetailViewModel(
    private val gameId: String,
    private val gameRepository: GameRepository,
    private val libraryRepository: LibraryRepository,
    private val trailerRepository: TrailerRepository,
    private val translator: DescriptionTranslator,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DetailUiState())
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    /** Emits the cover to show in the slot whenever it changes, for the shared slot stage. */
    private val _slotCover = MutableStateFlow<String?>(null)
    val slotCover: StateFlow<String?> = _slotCover.asStateFlow()

    private var mediaJob: Job? = null

    init {
        viewModelScope.launch {
            val cached = gameRepository.loadCached(gameId)
                ?: libraryRepository.storedGame(gameId)?.also { stored ->
                    // Re-seed the cache: artwork resolution reads and writes through it.
                    gameRepository.cacheGames(listOf(stored))
                }
            if (cached == null) {
                _uiState.update {
                    it.copy(isLoading = false, message = "Гру не знайдено в локальному кеші.")
                }
                return@launch
            }
            // Stored records can predate a title fix; give them a chance to heal before display.
            val game = gameRepository.repairTitle(cached)
            _uiState.update {
                it.copy(game = game, isLoading = false, coverStatus = statusFor(game))
            }
            _slotCover.value = game.displayCover
            libraryRepository.rememberRecent(game)
            observeEntry()
            loadMedia(game, game.activePlatform)
            loadFullDescription(game)
            loadTrailers(game)
        }
    }

    private fun observeEntry() {
        viewModelScope.launch {
            libraryRepository.entry(gameId).collect { entry ->
                _uiState.update { it.copy(entry = entry) }
            }
        }
    }

    /** Resolves box art and screenshots for [platform] and merges them into the page. */
    private fun loadMedia(game: Game, platform: String) {
        // Only the selected platform's artwork matters; a lookup for the previous selection would
        // otherwise keep running and could report its failure over the new platform's state.
        mediaJob?.cancel()
        mediaJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    screenshotsLoading = true,
                    screenshotStatus = "Завантажую скріншоти версії для ${platform.ifEmpty { "обраної платформи" }}…",
                )
            }
            val resolved = suspendRunCatching {
                gameRepository.resolveMedia(game, platform, includeScreenshots = true)
            }.getOrNull()

            if (resolved == null) {
                _uiState.update { state ->
                    state.copy(
                        screenshotsLoading = false,
                        screenshotStatus = "Скріншоти не завантажились.",
                        // A cover already on screen stays valid; only report a miss when there is
                        // nothing to show at all.
                        coverStatus = state.game?.takeIf { it.displayCover != null }
                            ?.let(::statusFor) ?: CoverStatus.Missing,
                    )
                }
                return@launch
            }

            // The user may have switched platform while this was in flight.
            if (_uiState.value.game?.activePlatform != platform) return@launch

            _uiState.update {
                // The full description may have landed while artwork was resolving; keep it.
                val description = listOfNotNull(it.game?.description, resolved.description)
                    .maxBy { text -> text.length }
                it.copy(
                    game = resolved.copy(description = description),
                    coverStatus = statusFor(resolved),
                    screenshotsLoading = false,
                    screenshotStatus = if (resolved.screenshots.isEmpty()) {
                        "Для цієї платформи скріншотів не знайдено."
                    } else {
                        ""
                    },
                )
            }
            _slotCover.value = resolved.displayCover
            _uiState.value.game?.let { libraryRepository.refreshSnapshot(it) }
        }
    }

    private fun loadTrailers(game: Game) {
        viewModelScope.launch {
            _uiState.update { it.copy(trailersLoading = true) }
            val trailers = suspendRunCatching { trailerRepository.trailers(game) }.getOrDefault(emptyList())
            _uiState.update { it.copy(trailers = trailers, trailersLoading = false) }
        }
    }

    /** Replaces the short rail extract with the article's full lead, if there is more to read. */
    private fun loadFullDescription(game: Game) {
        viewModelScope.launch {
            val full = suspendRunCatching { gameRepository.loadFullDescription(game) }.getOrNull()
                ?: return@launch
            _uiState.update { state ->
                state.copy(game = state.game?.copy(description = full.description))
            }
            _uiState.value.game?.let { libraryRepository.refreshSnapshot(it) }
        }
    }

    /**
     * Shows the description in Ukrainian, translating it on the device the first time; after that
     * the stored translation is used, and the toggle switches back to the original.
     */
    fun toggleTranslation() {
        val state = _uiState.value
        val game = state.game ?: return
        if (state.showTranslation) {
            _uiState.update { it.copy(showTranslation = false) }
            return
        }
        if (game.currentTranslation != null) {
            _uiState.update { it.copy(showTranslation = true) }
            return
        }
        if (state.translating) return
        viewModelScope.launch {
            _uiState.update { it.copy(translating = true) }
            val result = suspendRunCatching { translator.translate(game.description) }
            result.onSuccess { text ->
                val saved = gameRepository.saveTranslation(game, text)
                _uiState.update { current ->
                    current.copy(
                        game = current.game?.copy(
                            translatedDescription = saved.translatedDescription,
                            translatedDescriptionOf = saved.translatedDescriptionOf,
                        ),
                        translating = false,
                        showTranslation = true,
                    )
                }
                _uiState.value.game?.let { libraryRepository.refreshSnapshot(it) }
            }.onFailure {
                _uiState.update {
                    it.copy(
                        translating = false,
                        message = "Не вдалося перекласти. Для першого перекладу потрібен інтернет, " +
                            "щоб завантажити мовну модель.",
                    )
                }
            }
        }
    }

    /** Switches to another platform release, which has its own artwork. */
    fun selectPlatform(platform: String) {
        val game = _uiState.value.game ?: return
        if (platform == game.activePlatform || platform !in game.platforms) return
        val switched = game.copy(selectedPlatform = platform)
        _uiState.update { it.copy(game = switched, coverStatus = statusFor(switched)) }
        _slotCover.value = switched.displayCover
        viewModelScope.launch { gameRepository.cacheGames(listOf(switched)) }
        loadMedia(switched, platform)
    }

    fun toggleCollection() {
        val game = _uiState.value.game ?: return
        viewModelScope.launch {
            if (libraryRepository.isInCollection(game.id)) {
                val keptNotes = _uiState.value.entry?.notes.orEmpty().isNotEmpty()
                libraryRepository.removeFromCollection(game.id)
                showMessage(if (keptNotes) "Прибрано з колекції, нотатки збережено" else "Прибрано з колекції")
            } else {
                libraryRepository.addToCollection(game)
                showMessage("Додано до колекції")
            }
        }
    }

    fun toggleFavorite() {
        val game = _uiState.value.game ?: return
        viewModelScope.launch { libraryRepository.toggleFavorite(game) }
    }

    /**
     * Puts the game on the shelf for [status] — collecting it first if needed. One tap, saved at
     * once; the only confirmation is for the first placement, when the game joins the collection.
     */
    fun setStatus(status: PlayStatus) {
        val wasCollected = _uiState.value.isInCollection
        updateEntry { it.copy(status = status) }
        if (!wasCollected) showMessage("На полиці «${status.shelfName()}»")
    }

    fun setFormat(format: CopyFormat) = updateEntry { it.copy(format = format) }

    fun setPlayedOn(platform: String) = updateEntry { it.copy(playedOn = platform) }

    fun setRating(rating: Double?) = updateEntry { it.copy(rating = rating) }

    fun setOwned(owned: Boolean) = updateEntry { it.copy(owned = owned) }

    fun removeFromCollection() {
        if (_uiState.value.isInCollection) toggleCollection()
    }

    /** Applies one change on top of the stored entry and saves it straight away. */
    private fun updateEntry(change: (LibraryRepository.EntryFields) -> LibraryRepository.EntryFields) {
        val game = _uiState.value.game ?: return
        viewModelScope.launch { libraryRepository.editEntry(game, change) }
    }

    fun addNote(type: NoteType, title: String, body: String) {
        val game = _uiState.value.game ?: return
        if (body.isBlank()) {
            showMessage("Нотатка порожня")
            return
        }
        viewModelScope.launch {
            libraryRepository.addNote(game, type, title, body)
            showMessage("Нотатку збережено")
        }
    }

    fun deleteNote(noteId: String) {
        viewModelScope.launch { libraryRepository.deleteNote(noteId) }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun showMessage(message: String) {
        _uiState.update { it.copy(message = message) }
    }

    private fun statusFor(game: Game): CoverStatus = when {
        game.verifiedCover != null -> CoverStatus.Ready
        game.mediaFor().boxArtResolved -> CoverStatus.Missing
        else -> CoverStatus.Searching
    }
}

/** The collection shelf a status puts a game on, as the collection screen names it. */
fun PlayStatus.shelfName(): String = when (this) {
    PlayStatus.Playing -> "Граю зараз"
    PlayStatus.Replaying -> "Перепроходжу"
    PlayStatus.Planned -> "Беклог"
    PlayStatus.Paused -> "Відкладено"
    PlayStatus.Completed -> "Пройдено"
    PlayStatus.CompletedFully -> "Пройдено на 100%"
    PlayStatus.Dropped -> "Покинуто"
}
