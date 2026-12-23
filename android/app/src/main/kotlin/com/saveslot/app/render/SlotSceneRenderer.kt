package com.saveslot.app.render

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/** Where the cartridge is, relative to being fully seated in the slot. */
internal data class CartridgePose(
    val y: Float = 0f,
    val z: Float = 0f,
    val rotationX: Float = 0f,
    val rotationY: Float = 0f,
    val scale: Float = 1f,
)

/**
 * What the slot should be showing.
 *
 * Declarative rather than a queue of commands: only the newest request matters. Queueing meant
 * opening game A and then game B played A's insert to completion before starting B's, showing the
 * wrong cover for the best part of a second.
 *
 * @param cartridgeId identifies the seated cartridge; null means the slot should be empty. A change
 *   here animates, a change to [cover] alone only re-labels.
 */
internal class SlotTarget(
    val cartridgeId: String?,
    val cover: Bitmap?,
    val reducedMotion: Boolean,
)

/**
 * Renders the slot with the cartridge that is currently loaded, and animates it in and out.
 *
 * Frames are drawn on demand rather than continuously: with `RENDERMODE_WHEN_DIRTY` the GPU is idle
 * whenever nothing is moving, which on this screen is most of the time. Anything that changes the
 * image — a running animation, a tilt gesture settling, a new cover — asks for a redraw.
 */
class SlotSceneRenderer(
    private val onRequestRender: () -> Unit,
    /** Asks for a frame after a delay: the idle turn is slow enough not to need every vsync. */
    private val onRequestRenderDelayed: (Long) -> Unit = { onRequestRender() },
    private val onInsertComplete: () -> Unit,
    private val onEjectComplete: () -> Unit,
) : GLSurfaceView.Renderer, ReleasableRenderer {

    private val program = CartridgeProgram()
    private var groups: List<GpuGroup> = emptyList()
    private var model: CartridgeModel? = null
    private var cartridgeCenter = floatArrayOf(0f, 0f, 0f)

    private var viewportWidth = 1
    private var viewportHeight = 1

    private var coverTextureId = 0
    private var pendingCover: Bitmap? = null
    private var hasPendingCover = false

    private var pose = CartridgePose()
    private var animation: PoseAnimation? = null

    /** Latest requested state, consumed on the next frame. Written from the UI thread. */
    @Volatile
    private var requestedTarget: SlotTarget? = null

    /** What the slot is actually showing, so a repeated request is not re-animated. */
    private var currentCartridgeId: String? = null
    private var appliedCover: Bitmap? = null

    /**
     * Cartridge to insert once the cartridge currently in the slot has finished ejecting.
     *
     * Swapping games is physically two movements — the seated cartridge comes out, the new one goes
     * in — so a change of game runs an eject and then an insert rather than cutting straight to the
     * new cartridge. Non-null means an eject is playing on the old cartridge's behalf.
     */
    private var pendingInsert: SlotTarget? = null

    /** Motion preference from the newest target, needed at draw time for the idle float. */
    private var reducedMotion = false

    /** When the current idle float began, so it always starts from zero displacement. */
    private var idleStartNanos = 0L

    /** Whether a cartridge is loaded at all; when false the cartridge meshes are skipped. */
    @Volatile
    var hasCartridge: Boolean = false
        private set

    // Tilt follows the finger and eases back to centre on release.
    private var tiltX = 0f
    private var tiltY = 0f
    private var targetTiltX = 0f
    private var targetTiltY = 0f

    // How far the cartridge is pulled up out of the slot by the finger, 0 (seated) to 1. Written
    // from the UI thread; the GL thread follows it and springs it back to 0 on release.
    @Volatile
    private var targetPull = 0f
    private var pull = 0f
    private var pullVelocity = 0f

    @Volatile
    private var pullHeld = false

    private var lastFrameNanos = 0L

    /**
     * Camera framing, 0 = the console (slot and cartridge with room around them) to 1 = the
     * cartridge alone, nearly edge to edge. The camera moves in once the cartridge latches and backs
     * off as it is ejected, so seating a game reads as "picking it up to look at it".
     */
    private var zoom = 0f
    private var zoomFrom = 0f
    private var zoomTo = 0f
    private var zoomDelayNanos = 0L
    private var zoomDurationNanos = 0L
    private var zoomStartNanos = 0L

    /** Set once the model JSON has been parsed; buffers upload on the next GL frame. */
    fun setModel(model: CartridgeModel) {
        synchronized(this) {
            this.model = model
            this.cartridgeCenter = model.centerOf(CartridgeModel.ROLE_CARTRIDGE)
            groups = emptyList()
        }
        onRequestRender()
    }

    /**
     * Asks the slot to show [target].
     *
     * Replaces any earlier request outright, including one already animating, so navigating quickly
     * between games shows a single insert for the game the user actually landed on.
     */
    internal fun setTarget(target: SlotTarget) {
        requestedTarget = target
        onRequestRender()
    }

    @Volatile
    private var nudgeRequested = false

    /** A short upward kick the spring brings straight back: the hint that the cartridge pulls out. */
    fun nudge() {
        nudgeRequested = true
        onRequestRender()
    }

    /** Follows the finger while [held]; on release the cartridge springs back to its seat. */
    fun setPull(value: Float, held: Boolean) {
        targetPull = value.coerceIn(0f, 1f)
        pullHeld = held
        onRequestRender()
    }

    fun setTiltTarget(x: Float, y: Float) {
        targetTiltX = x.coerceIn(-MAX_TILT_X, MAX_TILT_X)
        targetTiltY = y.coerceIn(-MAX_TILT_Y, MAX_TILT_Y)
        onRequestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // The context is recreated on resume and after a context loss, so everything GL-side is
        // rebuilt here rather than assumed to survive.
        program.compile()
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        groups = emptyList()
        coverTextureId = 0
        // A fresh context has no textures: the seated cartridge needs its label uploaded again.
        if (hasCartridge && appliedCover != null) queueCover(appliedCover)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    override fun releaseGl() = release()

    /**
     * Share of the surface's height, from the top, that lies under the status bar. The scene is
     * framed in the part below it, while the backdrop and the surface run on up to the screen edge.
     */
    @Volatile
    var topInsetFraction: Float = 0f

    /**
     * False while the stage is folded away under the page: the idle turn stops, so a page being
     * read does not keep the GPU rendering a scene shrunk to a strip. Turning it back on wakes the
     * loop.
     */
    @Volatile
    var idleAllowed: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (value) onRequestRender()
        }

    override fun onDrawFrame(gl: GL10?) {
        ensureBuffers()
        applyPendingCover()
        applyRequestedTarget()

        val now = System.nanoTime()
        val deltaSeconds = if (lastFrameNanos == 0L) 0f else (now - lastFrameNanos) / 1_000_000_000f
        lastFrameNanos = now

        val stillAnimating = advanceAnimation(now) or advanceZoom(now)
        val stillSettling = settleTilt(deltaSeconds) or settlePull(deltaSeconds)

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        if (!program.isReady || groups.isEmpty()) return
        program.use()

        val inset = topInsetFraction.coerceIn(0f, 0.5f)
        val aspect = viewportWidth.toFloat() / (viewportHeight * (1f - inset))
        // The camera is placed to fit a box around what should be seen — wide, the console; close,
        // the cartridge — whatever the stage's proportions, so the cartridge's top edge is never
        // cut off and its width fills the stage as far as the height allows.
        val t = easeInOutCubic(zoom)
        val frameWidth = WIDE_FRAME_WIDTH + (CLOSE_FRAME_WIDTH - WIDE_FRAME_WIDTH) * t
        val frameBottom = WIDE_FRAME_BOTTOM + (CLOSE_FRAME_BOTTOM - WIDE_FRAME_BOTTOM) * t
        val frameTop = WIDE_FRAME_TOP + (CLOSE_FRAME_TOP - WIDE_FRAME_TOP) * t
        val frameCenter = (frameTop + frameBottom) / 2f
        val tanHalf = tan(Math.toRadians(FIELD_OF_VIEW_DEGREES / 2.0)).toFloat()
        val distance = max(
            (frameTop - frameBottom) / 2f / tanHalf,
            frameWidth / 2f / (tanHalf * aspect),
        ) + CARTRIDGE_FRONT_Z
        val camera = floatArrayOf(0f, frameCenter + distance * CAMERA_ELEVATION, distance)
        val projection = Mat4.perspective(
            fovYRadians = Math.toRadians(FIELD_OF_VIEW_DEGREES.toDouble()).toFloat(),
            aspect = aspect,
            // Clip planes hug the scene. With near at 1 the depth buffer spent nearly all its
            // precision on the first few units in front of the lens, and surfaces inside the
            // slot z-fought with the plastic in front of them, flickering through it.
            near = distance * 0.45f,
            far = distance * 1.8f + 200f,
        )
        val view = Mat4.lookAt(camera, floatArrayOf(0f, frameCenter, 0f), floatArrayOf(0f, 1f, 0f))
        // Squeeze the projection into the part of the surface below the status bar: clip-space y
        // maps [-1, 1] onto [-1, 1 - 2 * inset].
        val belowInset = Mat4.identity().also {
            it[5] = 1f - inset
            it[13] = -inset
        }
        program.setCamera(Mat4.multiply(Mat4.multiply(belowInset, projection), view), camera)

        val texture = coverTextureId.takeIf { it != 0 }

        // A seated cartridge is part of the console: it does not drift on its own. Instead the
        // whole piece, slot and cartridge together, turns very slowly as if on a display stand, so
        // the light keeps moving across the plastic and the label's laminate.
        val floating = hasCartridge && animation == null && !reducedMotion && idleAllowed
        var idleYaw = 0f
        var idlePitch = 0f
        if (floating) {
            if (idleStartNanos == 0L) idleStartNanos = now
            val seconds = (now - idleStartNanos) / 1_000_000_000f
            // The motion dies away while the cartridge is held, so the hand is what moves it, and
            // it eases in from rest rather than starting mid-swing.
            val calm = (1f - pull.coerceIn(0f, 1f)) * (seconds / IDLE_EASE_IN_SECONDS).coerceAtMost(1f)
            idleYaw = sin(seconds * IDLE_SWAY_RATE) * IDLE_SWAY_AMPLITUDE * calm
            idlePitch = sin(seconds * IDLE_PITCH_RATE) * IDLE_PITCH_AMPLITUDE * calm
        } else {
            idleStartNanos = 0L
        }
        val drawPose = withPull(pose)
        val scene = Mat4.multiply(Mat4.rotateX(tiltX + idlePitch), Mat4.rotateY(tiltY + idleYaw))

        for (group in groups) {
            if (group.role == CartridgeModel.ROLE_CARTRIDGE && !hasCartridge) continue
            val local = if (group.role == CartridgeModel.ROLE_CARTRIDGE) {
                Mat4.multiply(
                    Mat4.translate(0f, drawPose.y, drawPose.z),
                    Mat4.multiply(
                        Mat4.rotateX(drawPose.rotationX),
                        Mat4.multiply(Mat4.rotateY(drawPose.rotationY), Mat4.scale(drawPose.scale)),
                    ),
                )
            } else {
                Mat4.identity()
            }
            program.draw(group, Mat4.multiply(scene, local), texture)
        }

        // Keep asking for frames while anything is outstanding, including a target that arrived
        // after this frame began sampling state, and the idle float, which never finishes.
        val hasPendingTarget = requestedTarget != null
        if (stillAnimating || stillSettling || hasPendingTarget) {
            onRequestRender()
        } else if (floating) {
            // Nothing but the display-stand turn is moving: a few degrees a second reads as smooth
            // at 30 fps, and half the frames is half the GPU and battery on a page left open.
            onRequestRenderDelayed(IDLE_FRAME_INTERVAL_MS)
        } else {
            lastFrameNanos = 0L
        }
    }

    private fun ensureBuffers() {
        val currentModel = synchronized(this) { model } ?: return
        if (groups.isNotEmpty()) return
        groups = uploadModel(currentModel)
    }

    private fun applyPendingCover() {
        val bitmap = synchronized(this) {
            if (!hasPendingCover) return
            hasPendingCover = false
            pendingCover.also { pendingCover = null }
        }
        releaseTexture(coverTextureId)
        coverTextureId = bitmap?.let { uploadTexture(it) } ?: 0
    }

    /**
     * Reconciles what the slot shows with the newest request.
     *
     * Three cases: an empty slot inserts straight away, an occupied slot ejects the old cartridge
     * first and inserts the new one after, and the same cartridge with new artwork only re-labels —
     * so artwork resolving late never replays the insert.
     */
    private fun applyRequestedTarget() {
        val target = requestedTarget ?: return
        requestedTarget = null
        reducedMotion = target.reducedMotion

        if (target.cartridgeId == currentCartridgeId) {
            when {
                // Mid-swap: fold the change into the cartridge that is about to go in.
                pendingInsert != null -> pendingInsert = target
                target.cover !== appliedCover -> {
                    appliedCover = target.cover
                    queueCover(target.cover)
                    applyPendingCover()
                }
            }
            return
        }

        val wasSwapping = pendingInsert != null
        currentCartridgeId = target.cartridgeId

        when {
            target.cartridgeId == null -> {
                pendingInsert = null
                startEject(target.reducedMotion)
            }
            // Already ejecting for an earlier swap: keep that eject and just change what follows it,
            // so rapidly picking several games still plays one clean out-and-in.
            wasSwapping -> pendingInsert = target
            hasCartridge -> {
                pendingInsert = target
                startEject(target.reducedMotion)
            }
            else -> {
                pendingInsert = null
                startInsert(target)
            }
        }
    }

    private fun queueCover(bitmap: Bitmap?) {
        synchronized(this) {
            pendingCover = bitmap
            hasPendingCover = true
        }
    }

    private fun startInsert(target: SlotTarget) {
        appliedCover = target.cover
        queueCover(target.cover)
        applyPendingCover()
        hasCartridge = true
        // Start above and behind the slot, tilted, then drop into place. Any animation already
        // running is dropped: this is the cartridge the user is now looking at.
        pose = if (target.reducedMotion) {
            CartridgePose(y = 12f, z = 5f, rotationX = -0.03f, rotationY = 0.02f, scale = 0.99f)
        } else {
            CartridgePose(y = 48f, z = 23f, rotationX = -0.15f, rotationY = -0.17f, scale = 0.94f)
        }
        animation = PoseAnimation(
            from = pose,
            to = CartridgePose(),
            durationNanos = if (target.reducedMotion) INSERT_REDUCED_NANOS else INSERT_NANOS,
            easing = ::easeOutBackSoft,
            onFinished = onInsertComplete,
        )
        if (target.reducedMotion) {
            zoom = 1f
            zoomTo = 1f
        } else {
            // The camera starts moving in while the cartridge is still settling, so the two motions
            // read as one rather than as "insert, pause, zoom".
            startZoom(to = 1f, durationNanos = ZOOM_IN_NANOS, delayNanos = (INSERT_NANOS * 0.55f).toLong())
        }
    }

    private fun startZoom(to: Float, durationNanos: Long, delayNanos: Long = 0L) {
        zoomFrom = zoom
        zoomTo = to
        zoomDurationNanos = durationNanos
        zoomDelayNanos = delayNanos
        zoomStartNanos = 0L
    }

    private fun advanceZoom(nowNanos: Long): Boolean {
        if (zoom == zoomTo) return false
        if (zoomStartNanos == 0L) zoomStartNanos = nowNanos + zoomDelayNanos
        if (nowNanos < zoomStartNanos) return true
        val progress = if (zoomDurationNanos <= 0L) {
            1f
        } else {
            ((nowNanos - zoomStartNanos).toFloat() / zoomDurationNanos).coerceIn(0f, 1f)
        }
        zoom = zoomFrom + (zoomTo - zoomFrom) * progress
        if (progress >= 1f) zoom = zoomTo
        return true
    }

    private fun startEject(reducedMotion: Boolean) {
        appliedCover = null
        if (!hasCartridge) {
            animation = null
            // Nothing to eject; if this was the first half of a swap, go straight to the insert.
            pendingInsert?.let { next ->
                pendingInsert = null
                startInsert(next)
            } ?: onEjectComplete()
            return
        }
        // The camera backs off as the cartridge comes out.
        if (reducedMotion) {
            zoom = 0f
            zoomTo = 0f
        } else {
            startZoom(to = 0f, durationNanos = EJECT_NANOS + 160_000_000L)
        }
        // Leave from wherever the finger let go, not from the seat.
        val from = withPull(pose)
        pull = 0f
        targetPull = 0f
        pullVelocity = 0f
        animation = PoseAnimation(
            from = from,
            to = if (reducedMotion) {
                CartridgePose(y = 14f, z = 7f, rotationX = -0.05f, rotationY = 0.05f, scale = 0.98f)
            } else {
                CartridgePose(y = 38f, z = 20f, rotationX = -0.12f, rotationY = 0.12f, scale = 0.98f)
            },
            durationNanos = if (reducedMotion) EJECT_REDUCED_NANOS else EJECT_NANOS,
            easing = ::easeInOut,
            onFinished = {
                hasCartridge = false
                pose = CartridgePose()
                releaseTexture(coverTextureId)
                coverTextureId = 0
                onEjectComplete()
                // The old cartridge is out; drop the new one in behind it.
                pendingInsert?.let { next ->
                    pendingInsert = null
                    startInsert(next)
                }
            },
        )
    }

    private fun advanceAnimation(nowNanos: Long): Boolean {
        val current = animation ?: return false
        val progress = current.progress(nowNanos)
        pose = current.poseAt(progress)
        if (progress >= 1f) {
            animation = null
            current.onFinished()
            // An eject that is half of a swap starts the insert from inside onFinished, so report
            // whether anything is animating *now* rather than assuming the scene has come to rest.
            return animation != null
        }
        return true
    }

    /** The resting pose lifted by the current pull: up, slightly forward, tipping back. */
    private fun withPull(base: CartridgePose): CartridgePose {
        if (pull == 0f || !hasCartridge) return base
        return base.copy(
            y = base.y + pull * PULL_LIFT,
            z = base.z + pull * PULL_FORWARD,
            rotationX = base.rotationX - pull * PULL_TIP,
        )
    }

    /**
     * Held: the cartridge tracks the finger closely. Released: a damped spring pulls it back into
     * the slot, overshooting a touch so it visibly snaps home against the latch.
     */
    private fun settlePull(deltaSeconds: Float): Boolean {
        if (!hasCartridge) {
            pull = 0f
            pullVelocity = 0f
            return false
        }
        val dt = deltaSeconds.coerceIn(0f, 0.05f)
        if (nudgeRequested) {
            nudgeRequested = false
            pullVelocity += NUDGE_VELOCITY
            return true
        }
        if (pullHeld) {
            val factor = (PULL_FOLLOW_RATE * dt).coerceIn(0f, 1f)
            pull += (targetPull - pull) * factor
            pullVelocity = 0f
            return abs(targetPull - pull) > PULL_EPSILON || dt == 0f
        }
        val force = -PULL_SPRING * (pull - targetPull) - PULL_DAMPING * pullVelocity
        pullVelocity += force * dt
        pull += pullVelocity * dt
        if (abs(pull - targetPull) < PULL_EPSILON && abs(pullVelocity) < PULL_EPSILON) {
            pull = targetPull
            pullVelocity = 0f
            return false
        }
        return true
    }

    private fun settleTilt(deltaSeconds: Float): Boolean {
        if (abs(targetTiltX - tiltX) < TILT_EPSILON && abs(targetTiltY - tiltY) < TILT_EPSILON) {
            tiltX = targetTiltX
            tiltY = targetTiltY
            return false
        }
        // Frame-rate independent exponential approach, so the settle feels the same at 60 and 120Hz.
        val factor = (TILT_FOLLOW_RATE * deltaSeconds).coerceIn(0f, 1f)
        tiltX += (targetTiltX - tiltX) * factor
        tiltY += (targetTiltY - tiltY) * factor
        return true
    }

    /** Frees GL objects; called from the GL thread when the surface goes away. */
    fun release() {
        releaseGroups(groups)
        groups = emptyList()
        releaseTexture(coverTextureId)
        coverTextureId = 0
        program.release()
    }

    private class PoseAnimation(
        val from: CartridgePose,
        val to: CartridgePose,
        val durationNanos: Long,
        val easing: (Float) -> Float,
        val onFinished: () -> Unit,
    ) {
        private var startNanos = 0L

        fun progress(nowNanos: Long): Float {
            if (startNanos == 0L) startNanos = nowNanos
            if (durationNanos <= 0L) return 1f
            return ((nowNanos - startNanos).toFloat() / durationNanos).coerceIn(0f, 1f)
        }

        fun poseAt(progress: Float): CartridgePose {
            val t = easing(progress)
            return CartridgePose(
                y = lerp(from.y, to.y, t),
                z = lerp(from.z, to.z, t),
                rotationX = lerp(from.rotationX, to.rotationX, t),
                rotationY = lerp(from.rotationY, to.rotationY, t),
                scale = lerp(from.scale, to.scale, t),
            )
        }

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    }

    private companion object {
        const val INSERT_NANOS = 900_000_000L
        const val INSERT_REDUCED_NANOS = 260_000_000L
        const val EJECT_NANOS = 420_000_000L
        const val EJECT_REDUCED_NANOS = 180_000_000L

        const val MAX_TILT_X = 0.12f

        const val FIELD_OF_VIEW_DEGREES = 24f
        const val ZOOM_IN_NANOS = 820_000_000L

        /** Slight look-down, so the cartridge's top edge and the slot lip show depth. */
        const val CAMERA_ELEVATION = 0.07f

        /** Front face of the cartridge; distances are measured from here, not from its centre. */
        const val CARTRIDGE_FRONT_Z = 7.2f

        // Model units. The cartridge spans x ±48, y -1..137; the slot x ±56, y -12..15.
        /** Close: the cartridge about three-quarters of the stage wide, seated in the slot below. */
        const val CLOSE_FRAME_WIDTH = 132f
        const val CLOSE_FRAME_BOTTOM = -14f
        const val CLOSE_FRAME_TOP = 146f

        /** Wide: the whole console face, with headroom for the cartridge dropping in. */
        const val WIDE_FRAME_WIDTH = 178f
        const val WIDE_FRAME_BOTTOM = -22f
        const val WIDE_FRAME_TOP = 160f

        /** Model units the cartridge rises at full pull — about a third of its height. */
        const val PULL_LIFT = 46f
        const val PULL_FORWARD = 10f
        const val PULL_TIP = 0.1f
        const val PULL_FOLLOW_RATE = 22f
        const val PULL_SPRING = 210f
        const val PULL_DAMPING = 19f
        const val PULL_EPSILON = 0.002f
        const val NUDGE_VELOCITY = 2.4f
        const val MAX_TILT_Y = 0.23f
        const val TILT_EPSILON = 0.0005f
        const val TILT_FOLLOW_RATE = 6f

        /**
         * Idle turn of the whole console (slot and seated cartridge together), as on a slow display
         * stand: radians, on two detuned periods so it never reads as one repeating loop.
         * Suppressed under reduced motion, which also lets the surface go idle again.
         */
        /** Frame spacing while only the idle turn is moving (30 fps). */
        const val IDLE_FRAME_INTERVAL_MS = 33L
        const val IDLE_EASE_IN_SECONDS = 1.6f
        const val IDLE_SWAY_RATE = 0.43f
        const val IDLE_SWAY_AMPLITUDE = 0.035f
        const val IDLE_PITCH_RATE = 0.29f
        const val IDLE_PITCH_AMPLITUDE = 0.012f
    }
}
