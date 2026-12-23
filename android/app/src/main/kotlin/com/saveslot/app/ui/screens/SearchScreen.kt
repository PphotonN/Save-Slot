package com.saveslot.app.ui.screens

import com.saveslot.app.ui.components.swayWith
import com.saveslot.app.ui.components.ProvideSway
import com.saveslot.app.ui.components.SwayAxis
import com.saveslot.app.ui.components.rememberCartridgeSway
import com.saveslot.app.ui.components.ScreenTitle
import com.saveslot.app.ui.components.SelectablePill
import com.saveslot.app.ui.components.Eyebrow
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.SortOrder
import com.saveslot.app.ui.components.Dropdown
import com.saveslot.app.ui.components.GameCard
import com.saveslot.app.ui.components.InlineStatus
import com.saveslot.app.ui.components.LocalCartridgePreviews
import com.saveslot.app.ui.components.SearchField
import com.saveslot.app.ui.components.SectionHeading
import com.saveslot.app.ui.components.cardArtwork
import com.saveslot.app.ui.viewmodel.SearchViewModel

/**
 * Global search with collapsible platform, year, genre and sort refinements.
 *
 * The whole screen is one grid, with the header and filters as full-width spans, so there is a
 * single scroll container and the search field scrolls away with the results.
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onGameClick: (Game) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val taxonomy by viewModel.taxonomy.collectAsStateWithLifecycle()
    val recent by viewModel.recentQueries.collectAsStateWithLifecycle()
    val previews = LocalCartridgePreviews.current

    val idle = uiState.query.isBlank() && uiState.results.isEmpty() && !uiState.isLoading && !uiState.filters.isActive
    val gridSway = rememberCartridgeSway(SwayAxis.Vertical)
    ProvideSway(gridSway) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(GRID_COLUMNS),
        modifier = modifier.fillMaxSize().swayWith(gridSway),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {

        item(span = { GridItemSpan(maxLineSpan) }, key = "title") {
            ScreenTitle(
                eyebrow = "БУДЬ-ЯКА ГРА",
                title = "Пошук",
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }

        item(span = { GridItemSpan(maxLineSpan) }, key = "search-field") {
            SearchField(
                query = uiState.query,
                onQueryChange = viewModel::onQueryChange,
                onSubmit = viewModel::onQuerySubmit,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        item(span = { GridItemSpan(maxLineSpan) }, key = "heading") {
            SectionHeading(
                eyebrow = when {
                    uiState.results.isNotEmpty() -> "ЗНАЙДЕНО ${uiState.results.size}"
                    idle -> "ТОЧНИЙ ПОШУК"
                    else -> "РЕЗУЛЬТАТИ"
                },
                title = uiState.query.takeIf { it.isNotBlank() }?.let { "«$it»" }
                    ?: uiState.filters.genre.ifBlank { uiState.filters.platform }.ifBlank { "Платформа, жанр, рік" },
                modifier = Modifier.padding(start = 20.dp, end = 8.dp),
                action = {
                    TextButton(onClick = viewModel::toggleFilters) {
                        Text(
                            text = if (uiState.filtersExpanded) "Сховати" else "Фільтри",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                },
            )
        }

        item(span = { GridItemSpan(maxLineSpan) }, key = "filters") {
            AnimatedVisibility(visible = uiState.filtersExpanded) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Dropdown(
                        label = "Платформа",
                        options = listOf("" to "Усі") + taxonomy.platforms.map { it to it },
                        selected = uiState.filters.platform,
                        onSelect = { viewModel.onFiltersChange(uiState.filters.copy(platform = it)) },
                    )
                    Dropdown(
                        label = "Жанр",
                        options = listOf("" to "Усі") + taxonomy.genres.map { it to it },
                        selected = uiState.filters.genre,
                        onSelect = { viewModel.onFiltersChange(uiState.filters.copy(genre = it)) },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        YearField(
                            label = "Рік від",
                            value = uiState.filters.yearFrom,
                            onValueChange = {
                                viewModel.onFiltersChange(uiState.filters.copy(yearFrom = it))
                            },
                            modifier = Modifier.weight(1f),
                        )
                        YearField(
                            label = "Рік до",
                            value = uiState.filters.yearTo,
                            onValueChange = {
                                viewModel.onFiltersChange(uiState.filters.copy(yearTo = it))
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Dropdown(
                        label = "Сортування",
                        options = SORT_OPTIONS,
                        selected = uiState.sortOrder.name,
                        onSelect = { viewModel.onSortOrderChange(SortOrder.valueOf(it)) },
                    )
                    OutlinedButton(onClick = viewModel::resetFilters) { Text("Скинути") }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }, key = "status") {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                if (uiState.isLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                    )
                }
                // The heading already counts the results; the status line is for progress and errors.
                // Idle, the ideas below say what to do; the hint line would only repeat them.
                if (!idle && (uiState.results.isEmpty() || uiState.isLoading)) InlineStatus(uiState.status)
            }
        }

        // Before anything is typed: the searches that led somewhere last time.
        if (uiState.query.isBlank() && uiState.results.isEmpty() && recent.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "recent") {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Eyebrow("НЕЩОДАВНІ ПОШУКИ", modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::clearHistory) {
                            Text("Очистити", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        recent.forEach { query ->
                            SelectablePill(text = query, selected = false, onClick = { viewModel.searchFor(query) })
                        }
                    }
                }
            }
        }

        // Nothing typed and nothing found yet: somewhere to start.
        if (uiState.query.isBlank() && uiState.results.isEmpty() && !uiState.isLoading) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "ideas") {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Eyebrow("ІДЕЇ ДЛЯ ПОШУКУ")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SEARCH_IDEAS.forEach { idea ->
                            SelectablePill(text = idea, selected = false, onClick = { viewModel.searchFor(idea) })
                        }
                    }
                    if (taxonomy.genres.isNotEmpty()) {
                        Eyebrow("ЗА ЖАНРОМ", modifier = Modifier.padding(top = 6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            taxonomy.genres
                                .filter { it.length <= MAX_GENRE_IDEA_LENGTH && CYRILLIC.containsMatchIn(it) }
                                .take(GENRE_IDEAS)
                                .forEach { genre ->
                                SelectablePill(
                                    text = genre,
                                    selected = false,
                                    onClick = { viewModel.onFiltersChange(uiState.filters.copy(genre = genre)) },
                                )
                            }
                        }
                    }
                }
            }
        }

        items(uiState.results, key = { it.id }, contentType = { "game" }) { game ->
            GameCard(
                fillWidth = true,
                game = game,
                artwork = game.cardArtwork(),
                onClick = {
                    viewModel.rememberQuery()
                    onGameClick(game)
                },
                cartridgePreview = { key -> previews?.preview(key) },
            )
        }
    }
    }
}

@Composable
private fun YearField(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value.takeIf { it > 0 }?.toString().orEmpty(),
        onValueChange = { raw ->
            // Years are four digits at most; ignore anything else the keyboard produces.
            onValueChange(raw.filter(Char::isDigit).take(4).toIntOrNull() ?: 0)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

private val SORT_OPTIONS = listOf(
    SortOrder.Relevance.name to "Релевантність",
    SortOrder.NewestFirst.name to "Спочатку нові",
    SortOrder.OldestFirst.name to "Спочатку старі",
    SortOrder.Title.name to "За назвою",
)

private const val GRID_COLUMNS = 2

/** Starting points for an empty search: series people look up most. */
private val SEARCH_IDEAS = listOf(
    "Zelda", "Final Fantasy", "Silent Hill", "Metroid", "Persona",
    "Castlevania", "Resident Evil", "Hollow Knight", "Pokémon", "Mega Man",
)

private const val GENRE_IDEAS = 12

/** Short Ukrainian labels only: the learned taxonomy also holds English and very long ones. */
private const val MAX_GENRE_IDEA_LENGTH = 24
private val CYRILLIC = Regex("[а-яіїєґ]", RegexOption.IGNORE_CASE)
