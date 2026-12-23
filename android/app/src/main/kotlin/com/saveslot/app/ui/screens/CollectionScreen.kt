package com.saveslot.app.ui.screens

import com.saveslot.app.ui.components.swayWith
import com.saveslot.app.ui.components.ProvideSway
import com.saveslot.app.ui.components.SwayAxis
import com.saveslot.app.ui.components.rememberCartridgeSway
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material3.Button
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saveslot.app.domain.model.CollectionEntry
import com.saveslot.app.domain.model.CollectionFilter
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.PlayStatus
import com.saveslot.app.ui.components.CARD_ASPECT_RATIO
import com.saveslot.app.ui.components.CARD_PADDING
import com.saveslot.app.ui.components.COMPACT_CARD_WIDTH
import com.saveslot.app.ui.components.EmptyState
import com.saveslot.app.ui.components.Eyebrow
import com.saveslot.app.ui.components.GameCard
import com.saveslot.app.ui.components.LocalCartridgePreviews
import com.saveslot.app.ui.components.SectionHeading
import com.saveslot.app.ui.components.SelectablePill
import com.saveslot.app.ui.components.cardArtwork
import com.saveslot.app.ui.theme.LocalSaveSlotColors
import com.saveslot.app.ui.viewmodel.LibraryViewModel

/**
 * The personal archive as a set of shelves, one per play status: what is being played now, the
 * backlog, what is paused, finished or dropped. Cartridges stand on each shelf the way a physical
 * collection would; the status filters narrow which shelves (and which cartridges) are shown.
 */
@Composable
fun CollectionScreen(
    viewModel: LibraryViewModel,
    onGameClick: (Game) -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val previews = LocalCartridgePreviews.current
    val shelves = remember(entries) { shelvesOf(entries) }

    val pageSway = rememberCartridgeSway(SwayAxis.Vertical)
    ProvideSway(pageSway) {
    LazyColumn(
        modifier = modifier.fillMaxSize().swayWith(pageSway),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "heading") {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Eyebrow("ОСОБИСТИЙ АРХІВ")
                Text(
                    text = "Колекція",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (filter == CollectionFilter.All && entries.isNotEmpty()) {
                    Text(
                        text = summary(entries),
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalSaveSlotColors.current.muted,
                    )
                    averageRating(entries)?.let { average ->
                        Text(
                            text = "Середня оцінка ★ $average",
                            style = MaterialTheme.typography.labelLarge,
                            color = LocalSaveSlotColors.current.gold,
                        )
                    }
                }
            }
        }

        item(key = "filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FILTER_LABELS.forEach { (value, label) ->
                    SelectablePill(
                        text = label,
                        selected = filter == value,
                        onClick = { viewModel.setFilter(value) },
                    )
                }
            }
        }

        if (entries.isEmpty()) {
            item(key = "empty") {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    EmptyState(
                        title = if (filter == CollectionFilter.All) "Полиці ще порожні" else "Тут поки нічого",
                        description = if (filter == CollectionFilter.All) {
                            "Знайди гру й постав її на полицю — «Беклог», «Граю» чи «Пройдено». " +
                                "Її картридж з'явиться тут."
                        } else {
                            "Жодна гра з колекції не підходить під цей фільтр."
                        },
                    )
                    if (filter == CollectionFilter.All) {
                        Button(onClick = onOpenSearch) { Text("Знайти гру") }
                    }
                }
            }
        } else {
            shelves.forEach { shelf ->
                item(key = "shelf-${shelf.title}") {
                    Shelf(
                        title = shelf.title,
                        entries = shelf.entries,
                        onGameClick = onGameClick,
                        cartridgePreview = { key -> previews?.preview(key) },
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun Shelf(
    title: String,
    entries: List<CollectionEntry>,
    onGameClick: (Game) -> Unit,
    cartridgePreview: suspend (String) -> androidx.compose.ui.graphics.ImageBitmap?,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = entries.size.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        Box {
            // The plank, drawn behind the row at the height where the cartridges' feet are.
            ShelfPlank(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = PLANK_TOP),
            )
            val shelfSway = rememberCartridgeSway(SwayAxis.Horizontal)
            ProvideSway(shelfSway) {
            LazyRow(
                modifier = Modifier.swayWith(shelfSway),
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                items(entries, key = { it.game.id }, contentType = { "game" }) { entry ->
                    GameCard(
                        game = entry.game,
                        artwork = entry.game.cardArtwork(),
                        onClick = { onGameClick(entry.game) },
                        cartridgePreview = cartridgePreview,
                        compact = true,
                        onShelf = true,
                        caption = entry.rating?.let { "★ ${formatShelfRating(it)}" }
                            ?: entry.game.year?.toString(),
                    )
                }
            }
            }
        }
    }
}

/**
 * A shelf board: a lit top edge, a darker front face, and the soft shadow it throws on the wall.
 * Dark lacquered wood, so it reads as furniture without fighting the console palette.
 */
@Composable
private fun ShelfPlank(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.drawBehind {
            // Warm light washing down the wall onto the board, as from a strip under the shelf above.
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    1f to Color(0xFFFFB27A).copy(alpha = 0.06f),
                    startY = -size.height * 6f,
                    endY = 0f,
                ),
                topLeft = androidx.compose.ui.geometry.Offset(0f, -size.height * 6f),
                size = androidx.compose.ui.geometry.Size(size.width, size.height * 6f),
            )
        },
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(PLANK_TOP_FACE)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF5A4C3E), Color(0xFF433729)),
                    ),
                ),
        )
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(PLANK_FRONT_FACE)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF2E251C), Color(0xFF1E1813)),
                    ),
                ),
        )
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(PLANK_SHADOW)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent),
                    ),
                ),
        )
    }
}

private data class ShelfGroup(val title: String, val entries: List<CollectionEntry>)

/** Shelves in the order a player reads their backlog: now, next, later, done, abandoned. */
private fun shelvesOf(entries: List<CollectionEntry>): List<ShelfGroup> =
    SHELF_ORDER.mapNotNull { (status, title) ->
        entries
            .filter { it.status == status }
            .sortedByDescending { it.updatedAt }
            .takeIf { it.isNotEmpty() }
            ?.let { ShelfGroup(title, it) }
    }

private fun averageRating(entries: List<CollectionEntry>): String? {
    val rated = entries.mapNotNull { it.rating }
    if (rated.size < 2) return null
    return String.format(java.util.Locale.forLanguageTag("uk"), "%.1f", rated.average())
}

private fun formatShelfRating(rating: Double): String =
    if (rating % 1.0 == 0.0) rating.toInt().toString() else rating.toString().replace('.', ',')

private fun summary(entries: List<CollectionEntry>): String {
    val playing = entries.count { it.status == PlayStatus.Playing || it.status == PlayStatus.Replaying }
    val backlog = entries.count { it.status == PlayStatus.Planned }
    val done = entries.count { it.status == PlayStatus.Completed || it.status == PlayStatus.CompletedFully }
    return buildList {
        add("${entries.size} ${gamesWord(entries.size)}")
        if (playing > 0) add("граю $playing")
        if (backlog > 0) add("у беклозі $backlog")
        if (done > 0) add("пройдено $done")
    }.joinToString(" · ")
}

/** Ukrainian plural: 1 гра, 2–4 гри, 5+ ігор (11–14 are always ігор). */
private fun gamesWord(count: Int): String {
    val lastTwo = count % 100
    val last = count % 10
    return when {
        lastTwo in 11..14 -> "ігор"
        last == 1 -> "гра"
        last in 2..4 -> "гри"
        else -> "ігор"
    }
}

private val SHELF_ORDER = listOf(
    PlayStatus.Playing to "Граю зараз",
    PlayStatus.Replaying to "Перепроходжу",
    PlayStatus.Planned to "Беклог",
    PlayStatus.Paused to "Відкладено",
    PlayStatus.Completed to "Пройдено",
    PlayStatus.CompletedFully to "Пройдено на 100%",
    PlayStatus.Dropped to "Покинуто",
)

private val FILTER_LABELS = listOf(
    CollectionFilter.All to "Усе",
    CollectionFilter.Playing to "Граю",
    CollectionFilter.Planned to "Планую",
    CollectionFilter.Completed to "Пройдено",
    CollectionFilter.Owned to "Маю",
)

private val PLANK_TOP_FACE = 5.dp
private val PLANK_FRONT_FACE = 9.dp
private val PLANK_SHADOW = 12.dp

/**
 * Where the cartridges' feet are: the card's top padding plus the height of its cartridge frame.
 * A couple of dp up, so the cartridges stand on the board rather than hover over its edge.
 */
private val PLANK_TOP: Dp = CARD_PADDING + (COMPACT_CARD_WIDTH - CARD_PADDING * 2) / CARD_ASPECT_RATIO - 11.dp
