package com.saveslot.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Which way a list scrolls, and so which way its cartridges lean. */
enum class SwayAxis { Horizontal, Vertical }

/**
 * Inertia for cartridges in a scrolling list.
 *
 * The list's own scroll deltas (read through nested scroll, so nothing is consumed and the list
 * behaves exactly as before) set how far the cartridges lean: they lag behind fast motion like
 * objects with mass, and when the list stops they swing back through upright on an under-damped
 * spring and settle. One animated value per list, read by every card in its draw phase, so the
 * motion costs a redraw of the visible cards and never a recomposition.
 */
@Stable
class CartridgeSway internal constructor(
    private val scope: CoroutineScope,
    internal val axis: SwayAxis,
    private val density: Float,
) {
    /** Current lean in degrees; positive follows the content's motion. */
    internal val lean = Animatable(0f)

    private var lastNanos = 0L
    private var settle: Job? = null

    internal val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            val delta = if (axis == SwayAxis.Horizontal) consumed.x else consumed.y
            if (delta != 0f) push(delta)
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            release()
            return Velocity.Zero
        }
    }

    private fun push(deltaPx: Float) {
        val now = System.nanoTime()
        val seconds = if (lastNanos == 0L) FRAME_SECONDS else ((now - lastNanos) / 1e9f).coerceIn(0.004f, 0.05f)
        lastNanos = now
        val velocityDp = deltaPx / density / seconds
        val target = (velocityDp * DEGREES_PER_DP_PER_SECOND).coerceIn(-MAX_LEAN, MAX_LEAN)
        // Chasing a moving target with a soft spring keeps the lean's own velocity between frames:
        // that carried momentum is the inertia.
        scope.launch { lean.animateTo(target, FOLLOW) }
        release()
    }

    /** Once deltas stop arriving, let go: the cartridges swing back and wobble to rest. */
    private fun release() {
        settle?.cancel()
        settle = scope.launch {
            delay(SETTLE_DELAY_MILLIS)
            lastNanos = 0L
            lean.animateTo(0f, SWING)
        }
    }

    private companion object {
        const val FRAME_SECONDS = 1f / 60f
        const val DEGREES_PER_DP_PER_SECOND = 0.013f
        const val MAX_LEAN = 18f
        const val SETTLE_DELAY_MILLIS = 70L
        val FOLLOW = spring<Float>(dampingRatio = 0.8f, stiffness = 420f)
        val SWING = spring<Float>(dampingRatio = 0.32f, stiffness = Spring.StiffnessLow)
    }
}

/** The nearest horizontal list's sway (rails, shelves), if any. */
val LocalSwayTurn = compositionLocalOf<CartridgeSway?> { null }

/** The nearest vertical list's sway (pages, grids), if any. */
val LocalSwayPitch = compositionLocalOf<CartridgeSway?> { null }

@Composable
fun rememberCartridgeSway(axis: SwayAxis): CartridgeSway {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    return remember(axis, density) { CartridgeSway(scope, axis, density) }
}

/** Feeds a list's scrolling into [sway]; put it on the list's modifier. */
fun Modifier.swayWith(sway: CartridgeSway): Modifier = nestedScroll(sway.connection)

/** Makes [sway] the one the cartridges inside [content] lean with. */
@Composable
fun ProvideSway(sway: CartridgeSway, content: @Composable () -> Unit) {
    val local = if (sway.axis == SwayAxis.Horizontal) LocalSwayTurn else LocalSwayPitch
    CompositionLocalProvider(local provides sway, content = content)
}
