package com.saveslot.app.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.saveslot.app.ui.theme.MonoFamily
import com.saveslot.app.ui.theme.BodyFamily
import com.saveslot.app.ui.theme.DisplayFamily
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.SingletonImageLoader
import com.saveslot.app.di.AppContainer
import com.saveslot.app.ui.components.CartridgePreviewProvider
import com.saveslot.app.ui.components.LocalCartridgePreviews
import com.saveslot.app.ui.components.SlotStage
import com.saveslot.app.ui.navigation.Destination
import com.saveslot.app.ui.navigation.TopLevelDestination
import com.saveslot.app.ui.screens.CollectionScreen
import com.saveslot.app.ui.screens.DetailScreen
import com.saveslot.app.ui.screens.DiscoverScreen
import com.saveslot.app.ui.screens.NotesScreen
import com.saveslot.app.ui.screens.SearchScreen
import com.saveslot.app.ui.screens.SettingsScreen
import com.saveslot.app.ui.theme.LocalSaveSlotColors
import com.saveslot.app.ui.viewmodel.DetailViewModel
import com.saveslot.app.ui.viewmodel.DiscoverViewModel
import com.saveslot.app.ui.viewmodel.LibraryViewModel
import com.saveslot.app.ui.viewmodel.SaveSlotViewModelFactory
import com.saveslot.app.ui.viewmodel.SearchViewModel
import com.saveslot.app.ui.viewmodel.SettingsViewModel
import com.saveslot.app.ui.viewmodel.SlotViewModel
import kotlinx.coroutines.delay

/**
 * The app shell: the screen graph and a floating navigation dock.
 *
 * Browsing tabs use the whole screen for their shelves. The console slot belongs to the game page
 * alone: opening a game seats its cartridge, leaving the page ejects it, and the dock steps aside
 * while a game is open.
 */
@Composable
fun SaveSlotApp(container: AppContainer) {
    // Variable fonts are instantiated per weight on first use, synchronously and on the main
    // thread, so the first screen to need a new weight stalls for it. Load every declared weight in
    // the background up front.
    val fontResolver = LocalFontFamilyResolver.current
    LaunchedEffect(fontResolver) {
        withContext(Dispatchers.IO) {
            listOf(DisplayFamily, BodyFamily, MonoFamily).forEach { family ->
                runCatching { fontResolver.preload(family) }
            }
        }
    }

    val context = LocalContext.current
    val imageLoader = SingletonImageLoader.get(context)
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val previewProvider = remember(container) {
        CartridgePreviewProvider(
            context = context,
            imageLoader = imageLoader,
            // The factory itself is process-scoped; only this thin wrapper is per-composition.
            factory = container.cartridgePreviewFactory,
        )
    }

    val slotViewModel: SlotViewModel = viewModel(
        factory = SaveSlotViewModelFactory.slot(container, imageLoader, context),
    )
    val stageState by slotViewModel.stageState.collectAsStateWithLifecycle()

    // Activity-scoped rather than per back-stack entry, so leaving the search tab with Back and
    // returning finds the last query and results instead of an empty field — and so a game page
    // can start a search ("more by this developer") in the same instance the tab shows.
    val activityViewModelStore = checkNotNull(LocalViewModelStoreOwner.current)
    val searchViewModel: SearchViewModel = viewModel(
        viewModelStoreOwner = activityViewModelStore,
        factory = SaveSlotViewModelFactory.search(container, imageLoader),
    )

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val onDetail = currentDestination?.hasRoute<Destination.Detail>() == true

    // The cartridge belongs to the game page: on any other screen the slot is empty, so the next
    // game page always seats its cartridge fresh.
    LaunchedEffect(onDetail, currentDestination != null) {
        if (currentDestination != null && !onDetail) slotViewModel.eject()
    }

    val navBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val tabPadding = PaddingValues(top = statusInset + 12.dp, bottom = navBarInset + DOCK_CLEARANCE)

    CompositionLocalProvider(LocalCartridgePreviews provides previewProvider) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            NavHost(
                navController = navController,
                startDestination = Destination.Discover,
                modifier = Modifier.fillMaxSize(),
                enterTransition = { fadeIn(tween(240, delayMillis = 60)) + scaleIn(tween(300), initialScale = 0.985f) },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(240, delayMillis = 60)) + scaleIn(tween(300), initialScale = 0.985f) },
                popExitTransition = { fadeOut(tween(160)) },
            ) {
                composable<Destination.Discover> {
                    val vm: DiscoverViewModel = viewModel(
                        factory = SaveSlotViewModelFactory.discover(container, imageLoader),
                    )
                    DiscoverScreen(
                        viewModel = vm,
                        onGameClick = { navController.openDetail(it.id) },
                        onOpenSearch = { navController.navigateTopLevel(Destination.Search) },
                        onOpenCollection = { navController.navigateTopLevel(Destination.Collection) },
                        contentPadding = tabPadding,
                    )
                }

                composable<Destination.Search> {
                    SearchScreen(
                        viewModel = searchViewModel,
                        onGameClick = { navController.openDetail(it.id) },
                        contentPadding = tabPadding,
                    )
                }

                composable<Destination.Collection> {
                    val vm: LibraryViewModel = viewModel(
                        factory = SaveSlotViewModelFactory.library(container, imageLoader),
                    )
                    CollectionScreen(
                        viewModel = vm,
                        onGameClick = { navController.openDetail(it.id) },
                        onOpenSearch = { navController.navigateTopLevel(Destination.Search) },
                        contentPadding = tabPadding,
                    )
                }

                composable<Destination.Notes> {
                    val vm: LibraryViewModel = viewModel(
                        factory = SaveSlotViewModelFactory.library(container, imageLoader),
                    )
                    NotesScreen(
                        viewModel = vm,
                        onGameClick = { navController.openDetail(it.id) },
                        contentPadding = tabPadding,
                    )
                }

                composable<Destination.Settings> {
                    val vm: SettingsViewModel = viewModel(
                        factory = SaveSlotViewModelFactory.settings(container, imageLoader),
                    )
                    val message by vm.message.collectAsStateWithLifecycle()
                    LaunchedEffect(message) {
                        message?.let {
                            snackbarHostState.showSnackbar(it)
                            vm.consumeMessage()
                        }
                    }
                    SettingsScreen(
                        viewModel = vm,
                        onTestHaptics = slotViewModel::testHaptics,
                        contentPadding = tabPadding,
                    )
                }

                composable<Destination.Detail>(
                    enterTransition = {
                        fadeIn(tween(260)) + slideInVertically(tween(420, easing = EaseOutCubic)) { it / 10 }
                    },
                    popExitTransition = {
                        fadeOut(tween(220)) + slideOutVertically(tween(260)) { it / 14 }
                    },
                ) { entry ->
                    val route = entry.toRoute<Destination.Detail>()
                    val vm: DetailViewModel = viewModel(
                        factory = SaveSlotViewModelFactory.detail(container, imageLoader, route.gameId),
                    )
                    val detailState by vm.uiState.collectAsStateWithLifecycle()
                    val slotCover by vm.slotCover.collectAsStateWithLifecycle()

                    // One statement of what the slot should hold, re-sent as the cover resolves.
                    LaunchedEffect(route.gameId, detailState.game?.title, slotCover) {
                        val game = detailState.game ?: return@LaunchedEffect
                        slotViewModel.show(game.id, game.title, slotCover)
                    }

                    // Leaving the page is the cartridge coming out: Back (or pulling it up) plays the
                    // eject, and the page closes as the cartridge clears the slot.
                    var leaving by remember { mutableStateOf(false) }
                    val leave = {
                        if (!leaving) {
                            leaving = true
                            slotViewModel.eject()
                        }
                    }
                    BackHandler(enabled = !leaving) { leave() }
                    LaunchedEffect(leaving) {
                        if (leaving) {
                            delay(if (stageState.reducedMotion) 90L else EJECT_BEFORE_CLOSE_MS)
                            navController.popBackStack()
                        }
                    }

                    val message = detailState.message
                    LaunchedEffect(message) {
                        message?.let {
                            snackbarHostState.showSnackbar(it)
                            vm.consumeMessage()
                        }
                    }

                    DetailScreen(
                        viewModel = vm,
                        onBack = leave,
                        onSearch = { query ->
                            searchViewModel.searchFor(query)
                            navController.navigateTopLevel(Destination.Search)
                        },
                        contentPadding = PaddingValues(bottom = navBarInset + 24.dp),
                        stage = { collapse ->
                            SlotStage(
                                state = stageState,
                                collapse = collapse,
                                onEjectRequested = leave,
                                onInsertComplete = slotViewModel::onInsertComplete,
                                onEjectComplete = slotViewModel::onEjectComplete,
                                onPullDetent = slotViewModel::onPullDetent,
                            )
                        },
                    )
                }
            }

            // Tabs scroll under a transparent status bar; this scrim keeps the clock readable and
            // lets the shelves dissolve into the top edge instead of being cut by it.
            if (!onDetail) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(statusInset + 18.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to MaterialTheme.colorScheme.background,
                                0.6f to MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
                                1f to Color.Transparent,
                            ),
                        ),
                )
            }

            AnimatedVisibility(
                visible = !onDetail,
                enter = slideInVertically(spring(dampingRatio = 0.8f, stiffness = 420f)) { it * 2 } + fadeIn(),
                exit = slideOutVertically(tween(220)) { it * 2 } + fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                NavigationDock(
                    current = currentDestination,
                    onSelect = { navController.navigateTopLevel(it.destination) },
                    modifier = Modifier.padding(bottom = navBarInset + 10.dp),
                )
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navBarInset + if (onDetail) 16.dp else DOCK_CLEARANCE),
            )
        }
    }
}

/**
 * The floating dock: five tabs on a plastic bar, the current one lit by an amber LED that slides
 * between them.
 */
@Composable
private fun NavigationDock(
    current: androidx.navigation.NavDestination?,
    onSelect: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = TopLevelDestination.entries
    val selectedIndex = items.indexOfFirst { current?.hierarchyMatches(it) == true }.coerceAtLeast(0)
    val indicator by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 380f),
        label = "dockIndicator",
    )
    val accent = MaterialTheme.colorScheme.primary
    val extraColors = LocalSaveSlotColors.current
    Row(
        modifier = modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .height(DOCK_HEIGHT)
            .shadow(18.dp, RoundedCornerShape(26.dp), ambientColor = Color.Black, spotColor = Color.Black)
            .clip(RoundedCornerShape(26.dp))
            .background(
                Brush.verticalGradient(listOf(Color(0xFF222227), Color(0xFF17171B))),
            )
            .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(26.dp))
            .drawBehind {
                // The lit well behind the current tab, gliding between positions.
                val slot = size.width / items.size
                val center = slot * (indicator + 0.5f)
                drawRoundRect(
                    color = accent.copy(alpha = 0.13f),
                    topLeft = Offset(center - slot * 0.42f, size.height * 0.14f),
                    size = Size(slot * 0.84f, size.height * 0.72f),
                    cornerRadius = CornerRadius(18.dp.toPx()),
                )
                // The LED: a short lit bar on the dock's top edge above the current tab.
                val ledY = 1.5.dp.toPx()
                drawRoundRect(
                    brush = Brush.radialGradient(
                        listOf(accent.copy(alpha = 0.6f), accent.copy(alpha = 0f)),
                        center = Offset(center, ledY),
                        radius = 22.dp.toPx(),
                    ),
                    topLeft = Offset(center - 22.dp.toPx(), 0f),
                    size = Size(44.dp.toPx(), 14.dp.toPx()),
                )
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(center - 11.dp.toPx(), 0f),
                    size = Size(22.dp.toPx(), 3.dp.toPx()),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { index, item ->
            val selected = index == selectedIndex
            val tint by animateColorAsState(
                targetValue = if (selected) accent else extraColors.muted,
                animationSpec = tween(220),
                label = "dockTint",
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelect(item) }
                    .semantics { this.selected = selected },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                Spacer(Modifier.height(3.dp))
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                    maxLines = 1,
                )
            }
        }
    }
}

private val DOCK_HEIGHT = 64.dp

/** Space the content leaves at the bottom so its last item can scroll clear of the dock. */
private val DOCK_CLEARANCE = 92.dp

/** The eject plays this long before the page closes: the cartridge is seen leaving. */
private const val EJECT_BEFORE_CLOSE_MS = 380L

/**
 * Switches bottom-bar tab, discarding any detail page (the cartridge is ejected by the
 * destination observer in [SaveSlotApp]).
 *
 * `launchSingleTop` plus popping to the start destination keeps the back stack from growing one
 * entry per tab press, which is the standard bottom-navigation contract.
 */
private fun NavHostController.navigateTopLevel(destination: Destination) {
    navigate(destination) {
        popUpTo(graph.startDestinationId) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private fun NavHostController.openDetail(gameId: String) {
    navigate(Destination.Detail(gameId)) { launchSingleTop = true }
}

private fun androidx.navigation.NavDestination.hierarchyMatches(
    item: TopLevelDestination,
): Boolean = when (item.destination) {
    Destination.Discover -> hasRoute<Destination.Discover>()
    Destination.Search -> hasRoute<Destination.Search>()
    Destination.Collection -> hasRoute<Destination.Collection>()
    Destination.Notes -> hasRoute<Destination.Notes>()
    Destination.Settings -> hasRoute<Destination.Settings>()
    else -> false
}
