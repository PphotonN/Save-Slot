package com.saveslot.app.ui.screens

import com.saveslot.app.ui.components.swayWith
import com.saveslot.app.ui.components.ProvideSway
import com.saveslot.app.ui.components.SwayAxis
import com.saveslot.app.ui.components.rememberCartridgeSway
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.saveslot.app.domain.model.Game
import com.saveslot.app.ui.components.EmptyState
import com.saveslot.app.ui.components.Eyebrow
import com.saveslot.app.ui.components.FALLBACK_PREVIEW_KEY
import com.saveslot.app.ui.components.GameCard
import com.saveslot.app.ui.components.InlineStatus
import com.saveslot.app.ui.components.LocalCartridgePreviews
import com.saveslot.app.ui.components.SectionHeading
import com.saveslot.app.ui.components.cardArtwork
import com.saveslot.app.ui.theme.LocalSaveSlotColors
import com.saveslot.app.ui.viewmodel.DiscoverViewModel
import com.saveslot.app.ui.viewmodel.LibraryStats
import java.time.LocalTime
import kotlinx.coroutines.launch

/**
 * Home: what is being played, what to play next, and a shelf of games to discover.
 *
 * The discovery shelf pages as it is scrolled, so it behaves like an endless shelf rather than a
 * fixed list the user can exhaust.
 */
@Composable
fun DiscoverScreen(
    viewModel: DiscoverViewModel,
    onGameClick: (Game) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenCollection: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val playing by viewModel.playing.collectAsStateWithLifecycle()
    val backlogPick by viewModel.backlogPick.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val railState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // Prefetch the next batch a few cards before the end so scrolling never stalls.
    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = railState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = railState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - PREFETCH_DISTANCE
        }
    }
    LaunchedEffect(railState) {
        snapshotFlow { shouldLoadMore && !uiState.isLoading }.collect { if (it) viewModel.loadMore() }
    }

    val spin = remember { Animatable(0f) }

    val pageSway = rememberCartridgeSway(SwayAxis.Vertical)
    ProvideSway(pageSway) {
    LazyColumn(
        modifier = modifier.fillMaxSize().swayWith(pageSway),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "masthead") {
            Masthead(onOpenSearch = onOpenSearch, modifier = Modifier.padding(horizontal = 20.dp))
        }

        if (stats.collected > 0) {
            item(key = "stats") {
                StatsStrip(stats, onClick = onOpenCollection, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }

        if (playing.isNotEmpty()) {
            item(key = "playing") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionHeading(
                        eyebrow = "У СЛОТІ",
                        title = "Зараз граю",
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    GameRail(games = playing, onGameClick = onGameClick)
                }
            }
        }

        backlogPick?.let { pick ->
            item(key = "backlog-pick") {
                BacklogPick(
                    game = pick,
                    onOpen = { onGameClick(pick) },
                    onAnother = viewModel::rerollBacklogPick,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        item(key = "discover") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionHeading(
                    eyebrow = "ДОБІРКА",
                    title = "Що оберемо сьогодні?",
                    modifier = Modifier.padding(start = 20.dp, end = 8.dp),
                    action = {
                        IconButton(onClick = {
                            scope.launch {
                                spin.snapTo(0f)
                                spin.animateTo(1f, tween(700))
                            }
                            viewModel.refresh()
                        }) {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = "Інша добірка",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.graphicsLayer { rotationZ = spin.value * 360f },
                            )
                        }
                    },
                )
                InlineStatus(uiState.status, modifier = Modifier.padding(horizontal = 20.dp))
                if (uiState.games.isEmpty() && uiState.isLoading) {
                    PlaceholderRail()
                } else if (uiState.games.isEmpty()) {
                    EmptyState(
                        title = "Каталог поки порожній",
                        description = "Перевір підключення до інтернету та спробуй оновити добірку.",
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                } else {
                    GameRail(
                        games = uiState.games,
                        listState = railState,
                        onGameClick = onGameClick,
                        loadingTail = uiState.isLoading,
                    )
                }
            }
        }

        if (recent.isNotEmpty()) {
            item(key = "recent") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionHeading(
                        eyebrow = "ІСТОРІЯ",
                        title = "Нещодавно відкриті",
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    GameRail(games = recent, onGameClick = onGameClick, compact = true)
                }
            }
        }

        if (stats.collected == 0) {
            item(key = "first-steps") {
                FirstSteps(onOpenSearch = onOpenSearch, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }
    }
}

@Composable
private fun Masthead(onOpenSearch: () -> Unit, modifier: Modifier = Modifier) {
    val extraColors = LocalSaveSlotColors.current
    val greeting = remember {
        when (LocalTime.now().hour) {
            in 5..11 -> "Доброго ранку"
            in 12..17 -> "Доброго дня"
            in 18..22 -> "Доброго вечора"
            else -> "Ще не спиш?"
        }
    }
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PowerLed()
                Text(
                    text = "SAVE SLOT",
                    style = MaterialTheme.typography.labelMedium,
                    color = extraColors.muted,
                )
            }
            Text(
                text = greeting,
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        IconButton(
            onClick = onOpenSearch,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(extraColors.plastic),
        ) {
            Icon(Icons.Filled.Search, contentDescription = "Пошук", tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** The console's power light: a small amber dot with a soft glow. */
@Composable
internal fun PowerLed(modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Box(
        modifier = modifier
            .size(10.dp)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(listOf(accent.copy(alpha = 0.55f), Color.Transparent)),
                    radius = size.minDimension,
                )
                drawCircle(color = accent, radius = size.minDimension * 0.3f)
            },
    )
}

@Composable
private fun StatsStrip(stats: LibraryStats, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val extraColors = LocalSaveSlotColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, extraColors.lineSoft, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
    ) {
        listOf(
            stats.collected to "в архіві",
            stats.playing to "граю",
            stats.backlog to "беклог",
            stats.finished to "пройдено",
        ).forEachIndexed { index, (value, label) ->
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = value.toString(),
                    style = MaterialTheme.typography.headlineMedium,
                    color = if (index == 1 && value > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = label.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = extraColors.muted,
                )
            }
        }
    }
}

/**
 * One game from the backlog, large: its cover blown up behind as a backdrop, the cartridge in front.
 */
@Composable
private fun BacklogPick(
    game: Game,
    onOpen: () -> Unit,
    onAnother: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extraColors = LocalSaveSlotColors.current
    val previews = LocalCartridgePreviews.current
    val cover = game.displayCover
    val cartridge by produceState<ImageBitmap?>(null, cover) {
        value = previews?.preview(cover ?: FALLBACK_PREVIEW_KEY)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(196.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onOpen),
    ) {
        if (cover != null) {
            AsyncImage(
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.35f; scaleX = 1.3f; scaleY = 1.3f },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Color.Transparent,
                        0.45f to MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        1f to MaterialTheme.colorScheme.surface,
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 8.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.width(132.dp).aspectRatio(0.77f)) {
                cartridge?.let {
                    Image(bitmap = it, contentDescription = null, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Eyebrow("ЩО ДАЛІ З БЕКЛОГУ")
                Text(
                    text = game.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(game.year?.toString(), game.genres.firstOrNull()).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = extraColors.muted,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOpen, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)) {
                        Text("Вставити", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = onAnother, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                        Text("Інша")
                    }
                }
            }
        }
    }
}

@Composable
private fun FirstSteps(onOpenSearch: () -> Unit, modifier: Modifier = Modifier) {
    val extraColors = LocalSaveSlotColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, extraColors.lineSoft, RoundedCornerShape(24.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Eyebrow("ПЕРШИЙ КАРТРИДЖ")
        Text(
            text = "Збери свій архів ігор",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "Знайди будь-яку гру, постав її на полицю «Беклог», «Граю» чи «Пройдено», " +
                "оціни й веди нотатки. Усе зберігається на телефоні.",
            style = MaterialTheme.typography.bodyMedium,
            color = extraColors.muted,
        )
        Button(onClick = onOpenSearch) { Text("Знайти гру") }
    }
}

/**
 * A horizontally scrolling shelf of cartridges.
 *
 * Safe to nest inside a vertical list: the scroll axes differ, so neither container has to measure
 * the other's unbounded dimension.
 */
@Composable
internal fun GameRail(
    games: List<Game>,
    onGameClick: (Game) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    compact: Boolean = false,
    loadingTail: Boolean = false,
) {
    val previews = LocalCartridgePreviews.current
    val railSway = rememberCartridgeSway(SwayAxis.Horizontal)
    ProvideSway(railSway) {
    LazyRow(
        state = listState,
        modifier = modifier.fillMaxWidth().swayWith(railSway),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(games, key = { it.id }, contentType = { "game" }) { game ->
            GameCard(
                game = game,
                artwork = game.cardArtwork(),
                onClick = { onGameClick(game) },
                cartridgePreview = { key -> previews?.preview(key) },
                compact = compact,
                modifier = Modifier.animateItem(),
            )
        }
        if (loadingTail) {
            items(2, key = { "tail-$it" }) { PlaceholderCard() }
        }
    }
    }
}

/** Plastic silhouettes standing in for a shelf that is still loading. */
@Composable
private fun PlaceholderRail() {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        userScrollEnabled = false,
    ) {
        items(4, key = { "placeholder-$it" }) { PlaceholderCard() }
    }
}

@Composable
private fun PlaceholderCard() {
    GameCard(
        game = PLACEHOLDER_GAME,
        artwork = com.saveslot.app.ui.components.CardArtwork.Searching,
        onClick = {},
        cartridgePreview = { null },
    )
}

private val PLACEHOLDER_GAME = Game(id = "placeholder", title = "")

private const val PREFETCH_DISTANCE = 3
