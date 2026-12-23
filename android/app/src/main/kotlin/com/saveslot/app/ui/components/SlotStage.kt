package com.saveslot.app.ui.components

import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import com.saveslot.app.render.GLTextureView
import kotlin.math.abs
import androidx.compose.ui.semantics.onClick
import androidx.compose.runtime.rememberUpdatedState
import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.saveslot.app.render.CartridgeModel
import com.saveslot.app.render.SlotTarget
import com.saveslot.app.render.SlotSceneRenderer
import com.saveslot.app.ui.theme.ConsoleAccent
import com.saveslot.app.ui.theme.ConsoleBackground
import com.saveslot.app.ui.theme.ConsolePanel

/** What the slot should currently be showing, as far as the UI is concerned. */
data class SlotStageState(
    val model: CartridgeModel? = null,
    val cover: Bitmap? = null,
    /** Stable identity of the seated cartridge; null means the slot is empty. */
    val loadedGameId: String? = null,
    val loadedGameTitle: String? = null,
    val reducedMotion: Boolean = false,
)

/**
 * The console face on a game page: a 3D slot the cartridge drops into, after which the camera
 * moves in until the cartridge fills nearly the whole width.
 *
 * Drawn into a [GLTextureView], an ordinary view, so the stage can fold away as the page scrolls:
 * [collapse] (0 = full, 1 = folded) shrinks the box and scales the scene down with it. The scene
 * keeps a fixed-size buffer — scaling a texture is free, re-allocating a GL surface every frame is
 * not — and [collapse] is read only in layout and draw, so scrolling never recomposes the stage.
 *
 * Rendering is on demand: the view redraws only while something moves, and pauses with the
 * lifecycle so a backgrounded app costs nothing.
 */
@Composable
fun SlotStage(
    state: SlotStageState,
    onEjectRequested: () -> Unit,
    onInsertComplete: () -> Unit,
    onEjectComplete: () -> Unit,
    modifier: Modifier = Modifier,
    collapse: () -> Float = { 0f },
    collapsedHeight: Dp = COLLAPSED_HEIGHT,
    onPullDetent: (Boolean) -> Unit = {},
) {
    // The view's touch listener is installed once; these keep it calling the latest lambdas.
    val currentEject by rememberUpdatedState(onEjectRequested)
    val currentDetent by rememberUpdatedState(onPullDetent)
    val currentInsertComplete by rememberUpdatedState(onInsertComplete)
    val currentEjectComplete by rememberUpdatedState(onEjectComplete)
    val lifecycleOwner = LocalLifecycleOwner.current
    val surfaceRef = remember { SlotSurfaceHolder() }
    val density = LocalDensity.current
    val collapsedPx = with(density) { collapsedHeight.roundToPx() }
    // The stage runs up under the status bar to the screen edge; the scene is framed below it.
    val insetPx = WindowInsets.statusBars.getTop(density)

    val renderer = remember {
        SlotSceneRenderer(
            onRequestRender = { surfaceRef.view?.requestRender() },
            onRequestRenderDelayed = { delay -> surfaceRef.view?.requestRenderDelayed(delay) },
            // Called on the GL thread; the callbacks touch view-model state and haptics.
            onInsertComplete = { surfaceRef.view?.post { currentInsertComplete() } },
            onEjectComplete = { surfaceRef.view?.post { currentEjectComplete() } },
        )
    }

    // The model arrives asynchronously; hand it over as soon as it is parsed.
    LaunchedEffect(state.model) {
        state.model?.let { renderer.setModel(it) }
    }

    // One declarative statement of what the slot should show. The renderer decides whether that
    // means animating a new cartridge in or just re-labelling the one already seated, so artwork
    // resolving late never replays the insert and a superseded game never animates at all.
    LaunchedEffect(state.loadedGameId, state.cover, state.reducedMotion) {
        renderer.setTarget(
            SlotTarget(
                cartridgeId = state.loadedGameId,
                cover = state.cover,
                reducedMotion = state.reducedMotion,
            ),
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> surfaceRef.view?.onResume()
                Lifecycle.Event.ON_PAUSE -> surfaceRef.view?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val emptyGlow by animateFloatAsState(
        targetValue = if (state.loadedGameTitle == null) 0.55f else 1f,
        animationSpec = tween(durationMillis = if (state.reducedMotion) 0 else 420),
        label = "slotGlow",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            // Full height follows the width, so the close-up fits any phone; collapsed height is
            // read here, in layout, so a scroll only re-lays-out the box.
            .layout { measurable, constraints ->
                val width = constraints.maxWidth
                val full = (width / STAGE_ASPECT).toInt()
                val folded = collapse().coerceIn(0f, 1f)
                val body = (full - (full - collapsedPx) * folded).toInt().coerceAtLeast(collapsedPx)
                val height = body + insetPx
                val placeable = measurable.measure(Constraints.fixed(width, height))
                layout(width, height) { placeable.place(0, 0) }
            }
            // Rounded where the stage meets the page; the corners flatten as it folds into a bar.
            .graphicsLayer {
                val radius = 28.dp * (1f - collapse().coerceIn(0f, 1f))
                shape = RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
                clip = true
            }
            .semantics {
                contentDescription = state.loadedGameTitle
                    ?.let { "Картридж у слоті: $it. Потягни вгору, щоб витягнути." }
                    ?: "Слот порожній"
                if (state.loadedGameId != null) {
                    onClick(label = "Витягнути картридж") {
                        onEjectRequested()
                        true
                    }
                }
            },
    ) {
        // The backdrop is laid out at full stage height whatever the fold, so its gradients are
        // built once: on the folding box itself every scroll frame was a resize, and each resize
        // rebuilt the native shaders.
        Box(
            modifier = Modifier
                .layout { measurable, constraints ->
                    val width = constraints.maxWidth
                    val full = (width / STAGE_ASPECT).toInt() + insetPx
                    val placeable = measurable.measure(Constraints.fixed(width, full))
                    layout(width, constraints.maxHeight) { placeable.place(0, 0) }
                }
                .drawWithCache {
                    val backdrop = slotBackdrop(size)
                    onDrawBehind { backdrop() }
                },
        )
        AndroidView(
            factory = { context ->
                GLTextureView(context).apply {
                    setRenderer(renderer)
                    val touch = StageTouch()
                    setOnTouchListener { _, event ->
                        handleTouch(event, touch, renderer, { currentEject() }, { currentDetent(it) })
                    }
                    surfaceRef.view = this
                }
            },
            onRelease = { surfaceRef.view = null },
            // The scene always renders at full size; folding scales the finished image down from
            // the top centre, which costs nothing and keeps the close-up framing intact.
            modifier = Modifier
                .layout { measurable, constraints ->
                    val width = constraints.maxWidth
                    val full = (width / STAGE_ASPECT).toInt() + insetPx
                    renderer.topInsetFraction = insetPx / full.toFloat()
                    val placeable = measurable.measure(Constraints.fixed(width, full))
                    layout(width, constraints.maxHeight) { placeable.place(0, 0) }
                }
                .graphicsLayer {
                    // Fold about the line under the status bar, so the cartridge shrinks toward
                    // it and never slides up under the clock.
                    // The cartridge shrinks away entirely: folded, the stage is only the title bar.
                    val folded = collapse().coerceIn(0f, 1f)
                    val scale = 1f - folded
                    renderer.idleAllowed = folded < IDLE_FOLD_LIMIT
                    scaleX = scale
                    scaleY = scale
                    alpha = (scale / FADE_OUT_BELOW).coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(0.5f, insetPx / size.height)
                },
        )

        // Soft vignette at the bottom edge, where the stage meets the page.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.6f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.30f * emptyGlow + 0.05f),
                    ),
                ),
        )

        if (state.loadedGameId == null) {
            Text(
                text = "NO GAME",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.18.em,
                color = ConsoleAccent.copy(alpha = 0.40f * emptyGlow),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxHeight(EMPTY_LABEL_HEIGHT_FRACTION)
                    .wrapContentHeight(Alignment.Bottom),
            )
        }
    }
}

/** Below this scale the shrinking cartridge fades out rather than becoming a speck. */
private const val FADE_OUT_BELOW = 0.35f

/** Past this much folding the scene stops its idle motion and stops rendering. */
private const val IDLE_FOLD_LIMIT = 0.08f

/** Puts the plate a little above the middle of the stage. */
private const val EMPTY_LABEL_HEIGHT_FRACTION = 0.44f

/**
 * Width over full height of the stage below the status bar: the close-up frame (132 × 160 model
 * units, see SlotSceneRenderer), so on any phone the cartridge spans about three-quarters of the
 * width, seated in the slot, with its top edge inside the frame.
 */
const val STAGE_ASPECT = 0.84f

/** Height of the stage once the page has scrolled into the text: just a bar for Back and the title. */
val COLLAPSED_HEIGHT = 58.dp

/**
 * The lit recess the slot sits in.
 *
 * A port of the web build's slot backdrop: a warm off-centre key light falling away to near-black,
 * plus a soft bloom above and left of centre. Two radial gradients rather than one, because the
 * bloom is offset from the main light and covers only part of the stage — a single gradient cannot
 * express that, and a plain vertical gradient loses the sense of a light source entirely.
 *
 * Stops and positions come from the CSS, expressed as fractions of the stage so they hold at any
 * size. The GL surface composites on top of this, so it shows through wherever the scene is
 * transparent.
 */
private fun slotBackdrop(size: Size): DrawScope.() -> Unit {
    val width = size.width
    val height = size.height

    // A soft overhead key, centred above the cartridge and spreading wide, so the light reads as
    // a lamp over the console rather than a spot on the wall; it runs up to the screen edge.
    val keyCenter = Offset(x = width * 0.5f, y = height * 0.30f)
    val keyBrush = Brush.radialGradient(
        colorStops = arrayOf(
            0.00f to Color(0xFF4A423B),
            0.30f to Color(0xFF2B2826),
            0.62f to Color(0xFF151416),
            1.00f to Color(0xFF0B0B0D),
        ),
        center = keyCenter,
        radius = maxOf(width, height) * 0.78f,
    )
    // Faint warm spill from the slot, where the cartridge's contacts meet the light.
    val spillBrush = Brush.radialGradient(
        colorStops = arrayOf(
            0.00f to Color(0xFFFFB27A).copy(alpha = 0.10f),
            1.00f to Color.Transparent,
        ),
        center = Offset(width * 0.5f, height * 0.92f),
        radius = width * 0.7f,
    )

    // Both brushes are built once per size and only replayed per frame.
    return {
        drawRect(brush = keyBrush)
        drawRect(brush = spillBrush)
    }
}

/** Mutable handle so callbacks can reach the surface without recomposing on every frame. */
private class SlotSurfaceHolder {
    var view: GLTextureView? = null
}

/**
 * Gestures on the console face.
 *
 * - Pull up on a seated cartridge to eject it, as from a real slot: it lifts against growing
 *   resistance; past [RELEASE_PULL] the latch lets go (a haptic detent), and letting go then
 *   ejects it. Letting go earlier springs it back into the slot.
 * - Any other drag tilts the scene.
 * - A tap nudges the cartridge up and back, hinting at the pull, rather than ejecting at once —
 *   a stray tap while scrolling should not pop the game out.
 */
private class StageTouch {
    var startX = 0f
    var startY = 0f
    var mode = Mode.Undecided
    var pastDetent = false

    enum class Mode { Undecided, Pull, Tilt }
}

private fun handleTouch(
    event: MotionEvent,
    touch: StageTouch,
    renderer: SlotSceneRenderer,
    onEjectRequested: () -> Unit,
    onDetent: (Boolean) -> Unit,
): Boolean {
    when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            touch.startX = event.x
            touch.startY = event.y
            touch.mode = StageTouch.Mode.Undecided
            touch.pastDetent = false
            return true
        }
        MotionEvent.ACTION_MOVE -> {
            val dx = event.x - touch.startX
            val up = touch.startY - event.y
            if (touch.mode == StageTouch.Mode.Undecided && kotlin.math.hypot(dx, up) > TAP_SLOP_PX) {
                touch.mode = if (renderer.hasCartridge && up > abs(dx)) {
                    StageTouch.Mode.Pull
                } else {
                    StageTouch.Mode.Tilt
                }
            }
            when (touch.mode) {
                StageTouch.Mode.Pull -> {
                    val pull = rubberBand(up)
                    renderer.setPull(pull, held = true)
                    val past = pull >= RELEASE_PULL
                    if (past != touch.pastDetent) {
                        touch.pastDetent = past
                        onDetent(past)
                    }
                }
                StageTouch.Mode.Tilt -> renderer.setTiltTarget(
                    x = (event.y - touch.startY) / TILT_DIVISOR_Y,
                    y = dx / TILT_DIVISOR_X,
                )
                StageTouch.Mode.Undecided -> Unit
            }
            return true
        }
        MotionEvent.ACTION_UP -> {
            renderer.setTiltTarget(0f, 0f)
            when (touch.mode) {
                StageTouch.Mode.Pull -> {
                    if (touch.pastDetent) onEjectRequested() else renderer.setPull(0f, held = false)
                }
                StageTouch.Mode.Undecided -> if (renderer.hasCartridge) {
                    // Lift a little and let the spring drop it home: "it comes out upwards".
                    renderer.nudge()
                }
                StageTouch.Mode.Tilt -> Unit
            }
            touch.mode = StageTouch.Mode.Undecided
            return true
        }
        MotionEvent.ACTION_CANCEL -> {
            renderer.setTiltTarget(0f, 0f)
            renderer.setPull(0f, held = false)
            touch.mode = StageTouch.Mode.Undecided
            return true
        }
    }
    return false
}

/** Finger travel in px → pull 0..1, stiffening the further it goes, like a latch spring. */
private fun rubberBand(travelPx: Float): Float =
    (1f - kotlin.math.exp(-travelPx.coerceAtLeast(0f) / PULL_TRAVEL_PX))

private const val TILT_DIVISOR_X = 380f
private const val TILT_DIVISOR_Y = 500f
private const val TAP_SLOP_PX = 24f
private const val PULL_TRAVEL_PX = 260f
private const val RELEASE_PULL = 0.6f
