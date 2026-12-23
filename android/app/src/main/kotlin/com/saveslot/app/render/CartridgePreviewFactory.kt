package com.saveslot.app.render

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import androidx.collection.LruCache
import com.saveslot.app.core.log.ImageLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Renders a cartridge holding a given cover into a bitmap, off-screen.
 *
 * The discovery and search screens can show dozens of cartridges at once. Giving each card its own
 * `GLSurfaceView` would mean dozens of EGL contexts and surfaces — expensive to create and a real
 * battery cost while scrolling. Instead one hidden pbuffer context renders each cover once, and the
 * resulting bitmap is cached and drawn as an ordinary image. Cards then cost no more than a photo,
 * while still showing the actual 3D cartridge.
 *
 * A drawn cartridge is also written to [diskCache], so a cover is rendered once per install rather
 * than once per eviction: after the first time, showing a card is a bitmap decode with no GL at all.
 *
 * All GL work is serialised through [mutex] and confined to [glDispatcher], because a single EGL
 * context cannot be current on two threads at once.
 */
class CartridgePreviewFactory(
    private val modelLoader: CartridgeModelLoader,
    private val diskCache: CartridgeDiskCache,
) {

    private val mutex = Mutex()

    /**
     * The one thread every GL call runs on.
     *
     * `eglMakeCurrent` binds the context to the calling thread and is called once, when the context
     * is created. `Dispatchers.Default` hands out whichever worker is free per dispatch, so renders
     * that landed on a different worker than the one that initialised drew into *no* current context:
     * the draw calls were dropped, `glReadPixels` returned zeroes, and the card showed a fully
     * transparent cartridge while still reporting a successful render. Confining the context and
     * every draw to a single thread is what makes the context valid for all of them.
     */
    private val glDispatcher = Executors.newSingleThreadExecutor { runnable ->
        // Background priority: card renders must never take CPU from the UI or render threads
        // while a list is being flung.
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "cartridge-gl")
    }.asCoroutineDispatcher()

    /**
     * Sized in bytes rather than entries, against the process heap limit.
     *
     * A fixed entry count is the wrong unit for bitmaps — 24 cartridges is 11 MB, which is a large
     * share of a small heap and far too little on a large one. An eviction now only costs a disk
     * decode rather than a re-render, but it is still worth holding a screen or two in memory.
     */
    private val cache = object : LruCache<String, Bitmap>(memoryCacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount

        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            ImageLog.d(TAG) {
                val reason = if (evicted) "evict" else "replace"
                "$reason     ${ImageLog.key(key)} ${cacheStats()}"
            }
        }
    }

    private var display: EGLDisplay? = null
    private var context: EGLContext? = null
    private var surface: EGLSurface? = null
    private var program: CartridgeProgram? = null
    private var groups: List<GpuGroup> = emptyList()
    private var cartridgeCenter = floatArrayOf(0f, 0f, 0f)
    private var initFailed = false

    /**
     * Returns the cartridge preview for [cover], rendering it if necessary.
     *
     * @param key stable cache key — normally the cover URL, so the same artwork is only rendered once.
     * @return the preview, or null when GL is unavailable, in which case callers fall back to
     *   drawing the cover art flat.
     */
    suspend fun preview(key: String, cover: Bitmap?): Bitmap? {
        cache[key]?.let { return it }

        // Already drawn on a previous run or before an eviction: decode it instead of rendering.
        // Deliberately outside the GL lock, so reads do not queue behind an in-flight render.
        diskCache.read(key)?.let { stored ->
            // Start the GPU upload now, on the render thread's own time, instead of during the
            // first frame that draws the card.
            stored.prepareToDraw()
            cache.put(key, stored)
            return stored
        }

        return withContext(glDispatcher) {
            val outcome = mutex.withLock {
                // Another caller may have produced this cover while this one waited for the lock.
                cache[key]?.let {
                    ImageLog.d(TAG) { "lock hit  ${ImageLog.key(key)} ${cacheStats()}" }
                    return@withLock Outcome(it, freshlyRendered = false)
                }
                if (initFailed) return@withLock Outcome(null, freshlyRendered = false)
                if (!ensureContext()) {
                    ImageLog.w(TAG) { "GL unavailable; cartridges disabled for this session" }
                    initFailed = true
                    return@withLock Outcome(null, freshlyRendered = false)
                }
                val drawn = runCatching { render(cover) }
                    .onFailure { error -> ImageLog.w(TAG, error) { "render threw ${ImageLog.key(key)}" } }
                    .getOrNull()
                if (drawn != null) {
                    cache.put(key, drawn)
                    ImageLog.d(TAG) { "put       ${ImageLog.key(key)} ${cacheStats()}" }
                }
                Outcome(drawn, freshlyRendered = drawn != null)
            }

            // Persist only a fresh render, and only after releasing the lock: encoding and file I/O
            // must not hold up the GL thread, which is the only thread that can draw the next
            // cartridge. Rewriting a cache hit would also churn the directory on every scroll.
            if (outcome.freshlyRendered && outcome.bitmap != null) {
                diskCache.write(key, outcome.bitmap)
            }
            outcome.bitmap?.prepareToDraw()
            outcome.bitmap
        }
    }

    private class Outcome(val bitmap: Bitmap?, val freshlyRendered: Boolean)

    fun cached(key: String): Bitmap? = cache[key]

    /** Occupancy and hit rate of the rendered-cartridge cache, for the artwork trace. */
    fun cacheStats(): String =
        "lru=${cache.size()}/${cache.maxSize()} hits=${cache.hitCount()} " +
            "misses=${cache.missCount()} evicted=${cache.evictionCount()}"

    private suspend fun ensureContext(): Boolean {
        if (context != null) return true

        val eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return failInit("eglGetDisplay")
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return failInit("eglInitialize")

        fun chooseConfig(samples: Int, depth: Int): EGLConfig? {
            val attributes = mutableListOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, depth,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                // A pbuffer, not a window surface: there is nothing on screen to attach to.
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            )
            if (samples > 0) attributes += listOf(EGL14.EGL_SAMPLE_BUFFERS, 1, EGL14.EGL_SAMPLES, samples)
            attributes += EGL14.EGL_NONE
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val ok = EGL14.eglChooseConfig(eglDisplay, attributes.toIntArray(), 0, configs, 0, 1, count, 0)
            return if (ok && count[0] > 0) configs[0] else null
        }
        // Multisampled for smooth silhouettes on the angled cartridge; plain where unsupported.
        val config = // 24-bit depth where offered: at 16 bits, parts a millimetre apart (the cartridge in the
            // slot's throat, the contacts) fight for the same depth and flicker as they move.
            chooseConfig(samples = 4, depth = 24) ?: chooseConfig(samples = 4, depth = 16)
                ?: chooseConfig(samples = 0, depth = 24) ?: chooseConfig(samples = 0, depth = 16)
            ?: return failInit("eglChooseConfig")

        val eglContext = EGL14.eglCreateContext(
            eglDisplay,
            config,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0,
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) return failInit("eglCreateContext")

        val eglSurface = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            config,
            intArrayOf(EGL14.EGL_WIDTH, WIDTH, EGL14.EGL_HEIGHT, HEIGHT, EGL14.EGL_NONE),
            0,
        )
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            return failInit("eglCreatePbufferSurface")
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            return failInit("eglMakeCurrent")
        }

        display = eglDisplay
        context = eglContext
        surface = eglSurface

        val model = modelLoader.load()
        cartridgeCenter = model.centerOf(CartridgeModel.ROLE_CARTRIDGE)
        program = CartridgeProgram().apply { compile() }
        groups = uploadModel(model, CartridgeModel.ROLE_CARTRIDGE)

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        if (groups.isEmpty()) return failInit("model carried no '${CartridgeModel.ROLE_CARTRIDGE}' geometry")
        ImageLog.d(TAG) {
            "GL ready  ${groups.size} groups, ${WIDTH}x$HEIGHT pbuffer, " +
                "context bound to ${Thread.currentThread().name}"
        }
        return true
    }

    private fun failInit(step: String): Boolean {
        ImageLog.w(TAG) { "GL init failed at $step (egl error 0x${EGL14.eglGetError().toString(16)})" }
        return false
    }

    private fun render(cover: Bitmap?): Bitmap? {
        val activeProgram = program ?: return null
        val textureId = cover?.let { uploadTexture(it) } ?: 0

        try {
            GLES20.glViewport(0, 0, WIDTH, HEIGHT)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            activeProgram.use()

            // Straight on, at the cartridge's own height: the card tilts the finished image as the
            // list moves, so the render itself is the face of the cartridge, square to the eye.
            val camera = floatArrayOf(0f, 62f, 320f)
            val projection = Mat4.perspective(
                fovYRadians = (26.0 * Math.PI / 180.0).toFloat(),
                aspect = WIDTH.toFloat() / HEIGHT.toFloat(),
                // Tight around the model (it spans ~20 units of depth at 320): depth precision is
                // spent where the geometry is, not on empty space in front of the lens.
                near = 220f,
                far = 440f,
            )
            val view = Mat4.lookAt(camera, floatArrayOf(0f, 62f, 0f), floatArrayOf(0f, 1f, 0f))
            // Small renders get a fraction of the close-up's micro-detail, which would only alias.
            activeProgram.setCamera(Mat4.multiply(projection, view), camera, detail = 0.35f)

            // A hair of downward tilt so the top edge catches the key light.
            val modelMatrix = Mat4.centeredTransform(
                center = cartridgeCenter,
                translateY = 0f,
                rotationX = 0.05f,
                rotationY = 0f,
                scale = 0.96f,
            )
            val texture = textureId.takeIf { it != 0 }
            for (group in groups) activeProgram.draw(group, modelMatrix, texture)

            // A dropped draw still read back a correctly sized, entirely transparent bitmap, so the
            // trace reported success for a blank cartridge. Ask GL whether it accepted the work.
            val error = GLES20.glGetError()
            if (error != GLES20.GL_NO_ERROR) {
                ImageLog.w(TAG) {
                    "GL error 0x${error.toString(16)} while drawing on " +
                        Thread.currentThread().name
                }
            }
            return readPixels()
        } finally {
            releaseTexture(textureId)
        }
    }

    /**
     * Read-back scratch buffer, reused across renders.
     *
     * Allocating a fresh 470 KB direct buffer per cartridge put real pressure on native memory —
     * with a screenful of cards it was megabytes of short-lived direct allocations, which is
     * precisely what triggers `NativeAlloc` collections. Only ever touched on [glDispatcher].
     */
    private val readBackBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4).order(ByteOrder.nativeOrder())

    /** Flip destination, also reused. Only touched on [glDispatcher]. */
    private val flippedBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4).order(ByteOrder.nativeOrder())

    private fun readPixels(): Bitmap {
        readBackBuffer.clear()
        GLES20.glReadPixels(0, 0, WIDTH, HEIGHT, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readBackBuffer)

        // GL's origin is bottom-left and Android's is top-left, so rows arrive inverted. Copying
        // them back-to-front is a handful of bulk buffer copies; the previous approach round-tripped
        // through a second full-size bitmap and a scaling Matrix, allocating and immediately
        // discarding ~470 KB per cartridge.
        val rowStride = WIDTH * 4
        flippedBuffer.clear()
        for (row in HEIGHT - 1 downTo 0) {
            readBackBuffer.limit((row + 1) * rowStride)
            readBackBuffer.position(row * rowStride)
            flippedBuffer.put(readBackBuffer)
        }
        readBackBuffer.clear()
        flippedBuffer.rewind()

        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(flippedBuffer)
        return bitmap
    }

    /** Tears down the hidden context; called when the app no longer needs previews. */
    suspend fun release() {
        // Teardown is GL work too, so it belongs on the thread the context is bound to.
        withContext(glDispatcher) {
            mutex.withLock {
                releaseGroups(groups)
                groups = emptyList()
                program?.release()
                program = null
                val eglDisplay = display
                if (eglDisplay != null) {
                    EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT,
                    )
                    surface?.let { EGL14.eglDestroySurface(eglDisplay, it) }
                    context?.let { EGL14.eglDestroyContext(eglDisplay, it) }
                    EGL14.eglTerminate(eglDisplay)
                }
                display = null
                surface = null
                context = null
                cache.evictAll()
                ImageLog.d(TAG) { "GL released" }
            }
        }
        glDispatcher.close()
    }

    private companion object {
        const val TAG = ImageLog.TAG_PREVIEW

        /** Matches the card aspect ratio (roughly 0.77) at a size that stays sharp on a phone. */
        const val WIDTH = 360
        const val HEIGHT = 468

        /** Share of the process heap the in-memory cartridges may occupy. */
        const val MEMORY_CACHE_FRACTION = 0.12

        /** Roughly two screens of cards at ~470 KB per cartridge. */
        const val MIN_MEMORY_CACHE_BYTES = 12 * 1024 * 1024

        fun memoryCacheBytes(): Int {
            val heap = Runtime.getRuntime().maxMemory()
            val share = (heap * MEMORY_CACHE_FRACTION).toLong()
            return share.coerceAtLeast(MIN_MEMORY_CACHE_BYTES.toLong())
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        }
    }
}
