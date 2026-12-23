package com.saveslot.app.ui.components

import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.saveslot.app.core.log.ImageLog
import com.saveslot.app.domain.model.Game
import com.saveslot.app.ui.theme.LocalSaveSlotColors

/** How the artwork for one card is currently doing. */
sealed interface CardArtwork {
    /** Nothing found yet; the artwork chain is still working. */
    data object Searching : CardArtwork

    /** Artwork the providers validated for this exact release. */
    data class Verified(val url: String) : CardArtwork

    /** Every source came up empty. */
    data object Missing : CardArtwork
}

fun Game.cardArtwork(): CardArtwork {
    verifiedCover?.let { return CardArtwork.Verified(it) }
    return if (mediaFor().boxArtResolved) CardArtwork.Missing else CardArtwork.Searching
}

/**
 * A game as a 3D cartridge standing on its shadow, with its title beneath.
 *
 * The cartridge is a bitmap produced once per cover by the off-screen renderer, face on, so a long
 * rail scrolls as cheaply as a list of photos. Depth comes from motion instead: the cartridge leans
 * with its list's scrolling ([CartridgeSway]) and a sheen crosses its face as it turns. Until the
 * render finishes a plastic silhouette holds the place.
 *
 * Touch is physical rather than a ripple: the cartridge sinks and tips back under the finger and
 * springs up on release.
 */
@Composable
fun GameCard(
    game: Game,
    artwork: CardArtwork,
    onClick: () -> Unit,
    cartridgePreview: suspend (String) -> androidx.compose.ui.graphics.ImageBitmap?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    /** Stood on a collection shelf: no shadow (the plank is the surface), title below the plank. */
    onShelf: Boolean = false,
    /** Optional line under the title, replacing year and genre (e.g. a shelf status). */
    caption: String? = null,
    /** Take the width the parent offers (a grid cell) instead of the rail's fixed card width. */
    fillWidth: Boolean = false,
) {
    val extraColors = LocalSaveSlotColors.current
    val coverUrl = when (artwork) {
        is CardArtwork.Verified -> artwork.url
        else -> null
    }
    // While a cover is still being looked for the silhouette breathes; only a game with no cover
    // anywhere gets the cartridge with the placeholder label.
    val previewKey = coverUrl ?: FALLBACK_PREVIEW_KEY.takeIf { artwork is CardArtwork.Missing }

    // Rendering the cartridge is asynchronous and cache-backed. A cartridge already in memory is
    // there from the first frame, with no fade and no pop: scrolling back over a list must not
    // replay its arrival.
    val previews = LocalCartridgePreviews.current
    val cachedAtStart = remember(previewKey) { previewKey?.let { previews?.cachedNow(it) } }
    val preview by produceState(
        initialValue = cachedAtStart,
        key1 = previewKey,
    ) {
        if (value != null) return@produceState
        val key = previewKey ?: return@produceState
        val startedAt = SystemClock.elapsedRealtime()
        value = cartridgePreview(key)
        ImageLog.d(ImageLog.TAG_CARD) {
            val outcome = if (value == null) "no cartridge" else "cartridge"
            "got    '${game.title}' $outcome in ${SystemClock.elapsedRealtime() - startedAt}ms"
        }
    }

    val turn = LocalSwayTurn.current
    val pitch = LocalSwayPitch.current
    // Each cartridge answers the list's motion a little differently, as real ones would.
    val heft = remember(game.id) { 0.82f + (game.id.hashCode() and 0xFF) / 255f * 0.36f }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 520f),
        label = "cardPress",
    )

    Column(
        modifier = modifier
            .then(
                if (fillWidth) Modifier.fillMaxWidth() else Modifier.width(if (compact) COMPACT_CARD_WIDTH else CARD_WIDTH),
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(CARD_PADDING),
        verticalArrangement = Arrangement.spacedBy(CARD_LINE_GAP),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(CARD_ASPECT_RATIO)
                .clearAndSetSemantics { contentDescription = "Обкладинка ${game.title}" },
            contentAlignment = Alignment.Center,
        ) {
            if (!onShelf) {
                // Contact shadow: the cartridge stands on the page rather than floating over it.
                // It tightens as the cartridge is pressed down onto it.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .drawWithCache {
                            val shadow = Brush.radialGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent),
                                center = Offset(size.width * 0.5f, size.height * 0.93f),
                                radius = size.width * 0.46f,
                            )
                            onDrawBehind {
                                val squeeze = 1f - press * 0.12f
                                val w = size.width * 0.86f * squeeze
                                drawOval(
                                    brush = shadow,
                                    topLeft = Offset((size.width - w) / 2f, size.height * 0.885f),
                                    size = Size(w, size.height * 0.095f),
                                )
                            }
                        },
                )
            }

            Crossfade(
                targetState = preview,
                animationSpec = tween(durationMillis = 260),
                label = "cartridgePreview",
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val sink = press
                        // Read here, in the draw phase: a swaying list redraws its cards, it never
                        // recomposes them.
                        val leanY = (turn?.lean?.value ?: 0f) * heft
                        val leanX = (pitch?.lean?.value ?: 0f) * heft
                        scaleX = 1f - sink * 0.045f
                        scaleY = 1f - sink * 0.045f
                        rotationX = sink * 9f - leanX
                        rotationY = -leanY
                        translationY = sink * 3.dp.toPx()
                        cameraDistance = 12f * density
                        transformOrigin = TransformOrigin(0.5f, 0.92f)
                    }
                    .drawWithContent {
                        drawContent()
                        // A sheen slides across the face as the cartridge turns, so the lean reads
                        // as light moving over plastic, not a picture being skewed.
                        val leanY = (turn?.lean?.value ?: 0f) * heft
                        val leanX = (pitch?.lean?.value ?: 0f) * heft
                        val strength = ((kotlin.math.abs(leanY) + kotlin.math.abs(leanX)) / 16f).coerceIn(0f, 1f)
                        if (strength > 0.02f && preview != null) {
                            val w = size.width
                            val h = size.height
                            val shift = (leanY + leanX * 0.6f) / 16f
                            val center = w * (0.5f - shift * 0.9f)
                            clipRect(left = w * 0.09f, top = h * 0.04f, right = w * 0.91f, bottom = h * 0.93f) {
                                drawRect(
                                    brush = Brush.linearGradient(
                                        0f to Color.Transparent,
                                        0.5f to Color.White.copy(alpha = 0.16f * strength),
                                        1f to Color.Transparent,
                                        start = Offset(center - w * 0.35f, 0f),
                                        end = Offset(center + w * 0.35f, h * 0.35f),
                                    ),
                                )
                            }
                        }
                    },
            ) { rendered ->
                if (rendered != null) {
                    PoppingCartridge(rendered, pop = rendered !== cachedAtStart)
                } else {
                    CartridgeSilhouette(searching = artwork is CardArtwork.Searching)
                }
            }
        }

        // On a shelf the plank runs under the cartridge, so the title clears it.
        if (onShelf) Spacer(Modifier.height(SHELF_TITLE_GAP - CARD_LINE_GAP))

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = game.title,
                style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                // Always two lines tall, so the line below sits level across a row.
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = caption ?: buildString {
                    append(game.year?.toString() ?: "—")
                    game.genres.firstOrNull()?.let { append(" · $it") }
                }.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = extraColors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A freshly rendered cartridge rises into place with a small spring, once. */
@Composable
private fun PoppingCartridge(bitmap: androidx.compose.ui.graphics.ImageBitmap, pop: Boolean) {
    val rise = remember(bitmap) { Animatable(if (pop) 0f else 1f) }
    if (pop) {
        LaunchedEffect(bitmap) {
            rise.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f))
        }
    }
    androidx.compose.foundation.Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.High,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val t = rise.value
                scaleX = 0.94f + 0.06f * t
                scaleY = 0.94f + 0.06f * t
                translationY = (1f - t) * 10.dp.toPx()
                transformOrigin = TransformOrigin(0.5f, 1f)
            },
    )
}

/** Plastic stand-in while the cartridge renders, breathing gently while its cover is looked for. */
@Composable
private fun CartridgeSilhouette(searching: Boolean) {
    val extraColors = LocalSaveSlotColors.current
    // Only a silhouette that is actually waiting on a search breathes: an infinite transition
    // asks for a frame every vsync, even when it animates between two equal values.
    val breathing = if (searching) {
        rememberInfiniteTransition(label = "silhouette").animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "silhouetteGlow",
        )
    } else {
        null
    }
    val glow: () -> Float = { breathing?.value ?: 0.35f }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .graphicsLayer {
                rotationY = -18f
                cameraDistance = 10f * density
                alpha = glow()
            }
            .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp, bottomStart = 6.dp, bottomEnd = 6.dp))
            .background(
                Brush.verticalGradient(listOf(extraColors.plastic.copy(alpha = 1f), MaterialTheme.colorScheme.surface)),
            ),
    )
}

internal val CARD_PADDING = 6.dp
internal val CARD_WIDTH = 156.dp
internal val COMPACT_CARD_WIDTH = 122.dp

/** On a shelf, room under the cartridge for the plank before the title. */
private val CARD_LINE_GAP = 8.dp
internal val SHELF_TITLE_GAP = 22.dp

/** How far down the card the rendered cartridge sits. */
private val CARTRIDGE_DROP = 0.dp

/** Cartridge proportions, matching the model's label face. */
internal const val CARD_ASPECT_RATIO = 0.77f

/** Cache key for the cartridge rendered with the placeholder label. */
internal const val FALLBACK_PREVIEW_KEY = "__save_slot_fallback__"
