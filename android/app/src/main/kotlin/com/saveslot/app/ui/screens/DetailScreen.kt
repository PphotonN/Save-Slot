package com.saveslot.app.ui.screens

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.size
import com.saveslot.app.ui.components.STAGE_ASPECT
import com.saveslot.app.ui.components.COLLAPSED_HEIGHT
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateContentSize
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Icon
import com.saveslot.app.ui.components.ScreenshotViewer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.itemsIndexed
import com.saveslot.app.ui.viewmodel.shelfName
import kotlin.math.roundToInt
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.Icons
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.TextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.saveslot.app.domain.model.CollectionEntry
import com.saveslot.app.domain.model.CopyFormat
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.NoteType
import com.saveslot.app.domain.model.PlayStatus
import com.saveslot.app.ui.components.Chip
import com.saveslot.app.ui.components.ConfirmDeleteNoteDialog
import com.saveslot.app.ui.components.ConsolePanel
import com.saveslot.app.ui.components.Dropdown
import com.saveslot.app.ui.components.Eyebrow
import com.saveslot.app.ui.components.InlineStatus
import com.saveslot.app.ui.components.SelectablePill
import com.saveslot.app.ui.components.SwitchRow
import com.saveslot.app.ui.components.TrailerSection
import com.saveslot.app.data.repository.TrailerRepository
import com.saveslot.app.core.translate.DescriptionTranslator
import com.saveslot.app.ui.theme.LocalSaveSlotColors
import com.saveslot.app.ui.util.formatDate
import com.saveslot.app.ui.viewmodel.CoverStatus
import com.saveslot.app.ui.viewmodel.DetailUiState
import com.saveslot.app.ui.viewmodel.DetailViewModel

/**
 * One game's page: the cartridge in the slot, then everything known about the game, then the
 * user's own record of it.
 *
 * The slot [stage] sits above the text and folds away as the page scrolls: scrolling up first
 * shrinks the stage, and only then moves the text; scrolling back down past the top unfolds it.
 */
@Composable
fun DetailScreen(
    viewModel: DetailViewModel,
    stage: @Composable (collapse: () -> Float) -> Unit,
    onBack: () -> Unit,
    onSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val game = uiState.game
    val listState = rememberLazyListState()

    val density = LocalDensity.current
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val foldRangePx = with(density) { (screenWidth / STAGE_ASPECT - COLLAPSED_HEIGHT).toPx() }.coerceAtLeast(1f)
    val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Roughly the hero's eyebrow and title: scrolled past this, the title is under the bar.
    val titleScrollPx = with(density) { 64.dp.toPx() }

    // The stage lies over the list, and the list's first item is a hole the stage's full height.
    // Scrolling that hole away is what folds the stage, so the fold is read straight off the
    // scroll position: only the stage re-lays-out as it folds, never the page under it.
    val folded: () -> Float = {
        if (listState.firstVisibleItemIndex > 0) {
            foldRangePx
        } else {
            listState.firstVisibleItemScrollOffset.toFloat().coerceAtMost(foldRangePx)
        }
    }

    // A stage left half folded is neither a view of the cartridge nor out of the way: once the
    // page comes to rest, it settles to whichever end is nearer.
    LaunchedEffect(listState, foldRangePx) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (scrolling || listState.firstVisibleItemIndex != 0) return@collect
                val offset = listState.firstVisibleItemScrollOffset.toFloat()
                if (offset <= 0f || offset >= foldRangePx) return@collect
                val target = if (offset < foldRangePx / 2f) -offset else foldRangePx - offset
                listState.animateScrollBy(target, spring(dampingRatio = 0.9f, stiffness = 380f))
            }
    }

    Box(modifier = modifier.fillMaxSize()) {

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "stage-space", contentType = "stage-space") {
            // 18 dp of air between the unfolded stage and the hero, less the list's item spacing.
            Spacer(Modifier.fillMaxWidth().height(statusInset + screenWidth / STAGE_ASPECT + 2.dp))
        }

        if (game == null) {
            item(key = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (uiState.isLoading) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    } else {
                        Text(
                            text = uiState.message ?: "Гру не знайдено.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalSaveSlotColors.current.muted,
                        )
                    }
                }
            }
            return@LazyColumn
        }

        item(key = "hero") { DetailHero(game = game, uiState = uiState, entry = uiState.entry, onSearch = onSearch) }

        if (game.platforms.size > 1) {
            item(key = "platforms") {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Eyebrow("ВЕРСІЯ ГРИ · ${game.platforms.size} ПЛАТФОРМ${platformsSuffix(game.platforms.size)}")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(game.platforms, key = { it }) { platform ->
                            SelectablePill(
                                text = platform,
                                selected = platform == game.activePlatform,
                                onClick = { viewModel.selectPlatform(platform) },
                            )
                        }
                    }
                }
            }
        }

        item(key = "actions") {
            ShelfPanel(
                collected = uiState.isInCollection,
                status = uiState.entry?.status,
                favorite = uiState.entry?.favorite == true,
                onAdd = { viewModel.setStatus(PlayStatus.Planned) },
                onStatus = viewModel::setStatus,
                onFavorite = viewModel::toggleFavorite,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        item(key = "about") {
            ConsolePanel(modifier = Modifier.padding(horizontal = 16.dp)) {
                Eyebrow("ПРО ГРУ")
                val translation = game.currentTranslation
                val text = (translation?.takeIf { uiState.showTranslation } ?: game.description).ifBlank {
                    "Докладний опис поки відсутній. Гру все одно можна додати до колекції " +
                        "та доповнити власними нотатками."
                }
                var expanded by remember(game.id) { mutableStateOf(false) }
                var overflows by remember(game.id, text) { mutableStateOf(false) }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else DESCRIPTION_PREVIEW_LINES,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
                    modifier = Modifier.animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
                )
                if (overflows || expanded) {
                    TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                        Text(if (expanded) "Згорнути" else "Читати далі")
                    }
                }
                if (DescriptionTranslator.needsTranslation(game.description)) {
                    TextButton(
                        onClick = viewModel::toggleTranslation,
                        enabled = !uiState.translating,
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text(
                            when {
                                uiState.translating -> "Перекладаю…"
                                uiState.showTranslation -> "Показати оригінал"
                                else -> "Перекласти українською"
                            },
                        )
                    }
                    if (uiState.showTranslation) {
                        Text(
                            text = "Машинний переклад на пристрої",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item(key = "gallery") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Eyebrow("ЯК ГРА ВИГЛЯДАЄ", modifier = Modifier.padding(horizontal = 16.dp))
                if (game.screenshots.isNotEmpty()) {
                    var viewing by remember(game.id) { mutableStateOf<Int?>(null) }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(game.screenshots, key = { _, url -> url }) { index, url ->
                            AsyncImage(
                                model = url,
                                contentDescription = "Скріншот з ${game.title}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .width(260.dp)
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(LocalSaveSlotColors.current.plastic)
                                    .clickable { viewing = index },
                            )
                        }
                    }
                    viewing?.let { index ->
                        ScreenshotViewer(
                            urls = game.screenshots,
                            startIndex = index,
                            title = game.title,
                            onDismiss = { viewing = null },
                        )
                    }
                }
                InlineStatus(
                    text = uiState.screenshotStatus,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        item(key = "trailers") {
            TrailerSection(
                trailers = uiState.trailers,
                loading = uiState.trailersLoading,
                youtubeSearchUrl = TrailerRepository.youtubeSearchUrl(game),
            )
        }

        item(key = "dossier") {
            ConsolePanel(modifier = Modifier.padding(horizontal = 16.dp)) {
                Eyebrow("ДОСЬЄ")
                FactRow("Розробник", game.developers, onSearch)
                FactRow("Видавець", game.publishers, onSearch)
                FactRow("Серія", game.series, onSearch)
                FactRow("Платформи", game.platforms, null)
                if (listOf(game.developers, game.publishers, game.series).any { it.isNotEmpty() }) {
                    Text(
                        text = "Торкнись імені, щоб знайти інші ігри.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalSaveSlotColors.current.muted,
                    )
                }
                if (listOf(game.developers, game.publishers, game.series, game.platforms).all { it.isEmpty() }) {
                    InlineStatus("Wikidata поки нічого не знає про авторів і платформи цієї гри.")
                }
            }
        }

        item(key = "research") {
            ResearchLinks(game = game, modifier = Modifier.padding(horizontal = 16.dp))
        }

        if (uiState.isInCollection) {
            item(key = "entry-editor") {
                CopyPanel(
                    entry = uiState.entry,
                    platforms = game.platforms,
                    defaultPlatform = game.activePlatform,
                    onRating = viewModel::setRating,
                    onFormat = viewModel::setFormat,
                    onPlayedOn = viewModel::setPlayedOn,
                    onOwned = viewModel::setOwned,
                    onRemove = viewModel::removeFromCollection,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        item(key = "note-editor") {
            NoteEditor(
                onSave = viewModel::addNote,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        val notes = uiState.entry?.notes.orEmpty()
        if (notes.isNotEmpty()) {
            item(key = "notes-heading") {
                Eyebrow("НОТАТКИ ПРО ЦЮ ГРУ", modifier = Modifier.padding(horizontal = 16.dp))
            }
            items(notes, key = { it.id }) { note ->
                ConsolePanel(modifier = Modifier.padding(horizontal = 16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = note.type.displayName(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = formatDate(note.updatedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalSaveSlotColors.current.muted,
                        )
                    }
                    Text(
                        text = note.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = note.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    var confirming by remember(note.id) { mutableStateOf(false) }
                    OutlinedButton(onClick = { confirming = true }) {
                        Text("Видалити")
                    }
                    if (confirming) {
                        ConfirmDeleteNoteDialog(
                            onConfirm = {
                                confirming = false
                                viewModel.deleteNote(note.id)
                            },
                            onDismiss = { confirming = false },
                        )
                    }
                }
            }
        }
    }

        // Over the list, so the text scrolls under the folded bar.
        Box(modifier = Modifier.align(Alignment.TopCenter)) {
            stage { folded() / foldRangePx }
        }

        // Once the cartridge has folded away and the page's own title has scrolled under the bar,
        // the bar takes over the title.
        val titleInBar by remember(foldRangePx) {
            derivedStateOf {
                listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > foldRangePx + titleScrollPx
            }
        }
        val barTitleAlpha by animateFloatAsState(
            targetValue = if (titleInBar && game != null) 1f else 0f,
            animationSpec = tween(durationMillis = 180),
            label = "barTitle",
        )

        // Back, over the stage. The system Back gesture does the same: it ejects, then closes.
        Row(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = 10.dp, top = 8.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.35f * (1f - barTitleAlpha))),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = game?.title.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .graphicsLayer {
                        alpha = barTitleAlpha
                        translationY = (1f - barTitleAlpha) * 6.dp.toPx()
                    },
            )
        }
    }
}

@Composable
private fun DetailHero(
    game: Game,
    uiState: DetailUiState,
    entry: CollectionEntry?,
    onSearch: (String) -> Unit,
) {
    val extraColors = LocalSaveSlotColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Eyebrow(
            listOfNotNull(
                game.activePlatform.ifEmpty { null },
                game.developers.firstOrNull(),
            ).joinToString(" · ").uppercase().ifEmpty { "ВІДЕОГРА" },
        )
        Text(
            text = game.title,
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (entry != null && entry.inCollection) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(entry.status.shelfName())
                entry.rating?.let { rating ->
                    Text(
                        text = "★ ${formatRating(rating)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = extraColors.gold,
                    )
                }
                if (entry.favorite) {
                    Text("♥", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (game.originalTitle.isNotBlank() && game.originalTitle != game.title) {
            Text(
                text = game.originalTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = extraColors.muted,
            )
        }
        // A Row would clip or squeeze chips that do not fit; FlowRow moves a chip that would
        // overflow onto the next line, so every genre stays fully readable on one line of its own.
        // All genres are shown now that they can wrap, rather than an arbitrary first two.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            game.year?.let { Chip(text = it.toString(), accent = true) }
            game.genres.forEach { genre -> Chip(text = genre, modifier = Modifier.clickable { onSearch(genre) }) }
        }
        when (uiState.coverStatus) {
            CoverStatus.Searching -> InlineStatus("Шукаю обкладинку…")
            CoverStatus.Missing -> InlineStatus("Обкладинку не знайдено")
            CoverStatus.Ready -> Unit
        }
    }
}

@Composable
private fun FactRow(label: String, values: List<String>, onSearch: ((String) -> Unit)?) {
    // An empty fact is noise ("Серія: немає даних" on every standalone game); it is left out.
    if (values.isEmpty()) return
    val extraColors = LocalSaveSlotColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = extraColors.muted,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            values.forEach { value ->
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (onSearch != null) MaterialTheme.colorScheme.onSurface else extraColors.muted,
                    modifier = if (onSearch != null) {
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(extraColors.plastic)
                            .clickable { onSearch(value) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    } else {
                        Modifier
                    },
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/**
 * Where to read further: the encyclopaedias, the store, and the sites players actually use to
 * decide whether to play something (how long it is, how it runs on PC, what it looks like moving).
 */
@Composable
private fun ResearchLinks(game: Game, modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val query = Uri.encode(game.originalTitle.ifBlank { game.title })
    val links = buildList {
        game.ukWikiTitle?.let { add("Вікіпедія" to "https://uk.wikipedia.org/wiki/${Uri.encode(it.replace(' ', '_'))}") }
        game.enWikiTitle?.let { add("Wikipedia (EN)" to "https://en.wikipedia.org/wiki/${Uri.encode(it.replace(' ', '_'))}") }
        game.steamAppId?.let { add("Steam" to "https://store.steampowered.com/app/$it/") }
        add("HowLongToBeat" to "https://howlongtobeat.com/?q=$query")
        if (game.platforms.any { it.contains("Windows", ignoreCase = true) || it.contains("PC", ignoreCase = false) }) {
            add("PCGamingWiki" to "https://www.pcgamingwiki.com/w/index.php?search=$query")
        }
        add("Геймплей на YouTube" to "https://www.youtube.com/results?search_query=$query+gameplay")
        add("Wikidata" to "https://www.wikidata.org/wiki/${game.id}")
    }
    ConsolePanel(modifier = modifier) {
        Eyebrow("ДОСЛІДИТИ ДАЛІ")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            links.forEach { (label, url) ->
                OutlinedButton(
                    onClick = { runCatching { uriHandler.openUri(url) } },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("$label ↗", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

private fun platformsSuffix(count: Int): String = when {
    count % 10 == 1 && count % 100 != 11 -> "А"
    count % 10 in 2..4 && count % 100 !in 12..14 -> "И"
    else -> ""
}

/**
 * Where the game stands in the backlog, set with one tap. Not yet collected, the main button adds
 * it to the backlog and the chips put it straight on another shelf; collected, the chips move it.
 */
@Composable
private fun ShelfPanel(
    collected: Boolean,
    status: PlayStatus?,
    favorite: Boolean,
    onAdd: () -> Unit,
    onStatus: (PlayStatus) -> Unit,
    onFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ConsolePanel(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Eyebrow(
                text = if (collected) "НА ПОЛИЦІ" else "ПОСТАВИТИ НА ПОЛИЦЮ",
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onFavorite) {
                Icon(
                    imageVector = if (favorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (favorite) "Прибрати з улюблених" else "До улюблених",
                    tint = if (favorite) MaterialTheme.colorScheme.primary else LocalSaveSlotColors.current.muted,
                )
            }
        }
        if (!collected) {
            Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
                Text("Додати в беклог")
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SHELF_STATUSES.forEach { option ->
                SelectablePill(
                    text = option.shelfName(),
                    selected = collected && status == option,
                    onClick = { onStatus(option) },
                )
            }
        }
    }
}

/**
 * The user's own copy: rating, format, platform played on, ownership. Every control saves as soon
 * as it changes, so there is nothing to forget to save.
 */
@Composable
private fun CopyPanel(
    entry: CollectionEntry?,
    platforms: List<String>,
    defaultPlatform: String,
    onRating: (Double?) -> Unit,
    onFormat: (CopyFormat) -> Unit,
    onPlayedOn: (String) -> Unit,
    onOwned: (Boolean) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extraColors = LocalSaveSlotColors.current
    // The slider moves freely and is saved when the finger lifts; a saved change from elsewhere
    // re-seeds it.
    var rating by remember(entry?.game?.id) { mutableStateOf(entry?.rating?.toFloat() ?: 0f) }
    LaunchedEffect(entry?.rating) { rating = entry?.rating?.toFloat() ?: 0f }
    val playedOn = entry?.playedOn?.ifEmpty { null } ?: defaultPlatform

    ConsolePanel(modifier = modifier) {
        Eyebrow("МОЯ КОПІЯ")

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Оцінка",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (rating > 0f) "${formatRating(rating.toDouble())} / 10" else "без оцінки",
                style = MaterialTheme.typography.titleMedium,
                color = if (rating > 0f) MaterialTheme.colorScheme.primary else extraColors.muted,
            )
        }
        Slider(
            value = rating,
            onValueChange = { rating = (it * 2).roundToInt() / 2f },
            onValueChangeFinished = { onRating(rating.takeIf { it > 0f }?.toDouble()) },
            valueRange = 0f..10f,
            // Half-point steps: 21 positions, 19 between the ends. The step dots are hidden: 21 of
            // them read as noise, and the value beside the label already says where it stopped.
            steps = 19,
            colors = SliderDefaults.colors(
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )

        Text("Формат", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FORMAT_OPTIONS.forEach { (key, label) ->
                SelectablePill(
                    text = label,
                    selected = (entry?.format ?: CopyFormat.Unknown).storageKey == key,
                    onClick = { onFormat(CopyFormat.fromKey(key)) },
                )
            }
        }

        if (platforms.size > 1) {
            Text("Граю на", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                platforms.forEach { platform ->
                    SelectablePill(
                        text = platform,
                        selected = platform == playedOn,
                        onClick = { onPlayedOn(platform) },
                    )
                }
            }
        }

        SwitchRow(
            title = "Маю цю гру",
            description = "Фізична або цифрова копія",
            checked = entry?.owned ?: false,
            onCheckedChange = onOwned,
        )
        TextButton(onClick = onRemove, contentPadding = PaddingValues(0.dp)) {
            Text("Прибрати з колекції", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun NoteEditor(
    onSave: (NoteType, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var type by rememberSaveable { mutableStateOf(NoteType.Impression) }
    var title by rememberSaveable { mutableStateOf(NoteType.Impression.defaultTitle()) }
    var body by rememberSaveable { mutableStateOf("") }

    ConsolePanel(modifier = modifier) {
        Eyebrow("НОВА НОТАТКА")
        Dropdown(
            label = "Тип",
            options = NOTE_TYPE_OPTIONS,
            selected = type.storageKey,
            onSelect = { key ->
                val next = NoteType.fromKey(key)
                // A title still at the previous type's default follows the type; a typed one stays.
                if (title.isBlank() || title == type.defaultTitle()) title = next.defaultTitle()
                type = next
            },
        )
        OutlinedTextField(
            value = title,
            onValueChange = { if (it.length <= MAX_NOTE_TITLE) title = it },
            label = { Text("Назва") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = body,
            onValueChange = { body = it },
            label = { Text("Що варто запам’ятати про цю гру?") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = {
                onSave(type, title, body)
                body = ""
            },
            enabled = body.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Зберегти нотатку")
        }
    }
}

/** In the order a player moves a game through them. */
private val SHELF_STATUSES = listOf(
    PlayStatus.Planned,
    PlayStatus.Playing,
    PlayStatus.Completed,
    PlayStatus.CompletedFully,
    PlayStatus.Paused,
    PlayStatus.Replaying,
    PlayStatus.Dropped,
)

private val FORMAT_OPTIONS = listOf(
    CopyFormat.Unknown.storageKey to "Не вказано",
    CopyFormat.Physical.storageKey to "Фізична",
    CopyFormat.Digital.storageKey to "Цифрова",
    CopyFormat.Cartridge.storageKey to "Картридж",
    CopyFormat.Disc.storageKey to "Диск",
    CopyFormat.Collector.storageKey to "Колекційне видання",
    CopyFormat.Backup.storageKey to "Резервна копія",
)

private fun NoteType.defaultTitle(): String =
    NOTE_TYPE_OPTIONS.firstOrNull { it.first == storageKey }?.second ?: "Нотатка"

private val NOTE_TYPE_OPTIONS = listOf(
    NoteType.Impression.storageKey to "Враження",
    NoteType.Walkthrough.storageKey to "Проходження",
    NoteType.Technical.storageKey to "Технічна",
    NoteType.Translation.storageKey to "Переклад або мод",
    NoteType.CopyCondition.storageKey to "Стан копії",
)

/** "7" and "7,5" (Ukrainian decimal comma) rather than the "7.0" a Double prints. */
private fun formatRating(rating: Double?): String = when {
    rating == null -> ""
    rating % 1.0 == 0.0 -> rating.toInt().toString()
    else -> rating.toString().replace('.', ',')
}

private const val MAX_NOTE_TITLE = 80

/** Scrolled back to within this many px of the top, the page is no longer "being read". */
/** Lines of description shown before "Читати далі". */
private const val DESCRIPTION_PREVIEW_LINES = 9
