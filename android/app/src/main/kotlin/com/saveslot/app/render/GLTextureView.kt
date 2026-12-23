package com.saveslot.app.render

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.TextureView

/**
 * An OpenGL ES 2 view that draws into a [TextureView] instead of a separate surface.
 *
 * `GLSurfaceView` composites its own window surface, which the compositor places independently of
 * the view tree: it cannot be clipped by rounded corners, faded, scaled or moved with an animation,
 * and inside anything that scrolls it trails its layout slot. A TextureView is an ordinary view, so
 * the slot can grow, shrink and slide with the page. The cost — one extra texture composite per
 * frame — is irrelevant for a single on-demand scene.
 *
 * The renderer contract is [GLSurfaceView.Renderer], so renderers work in either host. Frames are
 * drawn on demand: [requestRender] wakes the render thread, which otherwise sleeps.
 */
class GLTextureView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    private var renderer: GLSurfaceView.Renderer? = null
    private var thread: RenderThread? = null

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun setRenderer(renderer: GLSurfaceView.Renderer) {
        this.renderer = renderer
    }

    /** Draws a frame no sooner than [delayMs] from now, unless something asks for one earlier. */
    fun requestRenderDelayed(delayMs: Long) {
        thread?.requestRenderDelayed(delayMs)
    }

    fun requestRender() {
        thread?.requestRender()
    }

    /** Stops drawing while the host is paused; the surface and context are kept. */
    fun onPause() {
        thread?.setPaused(true)
    }

    fun onResume() {
        thread?.setPaused(false)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val activeRenderer = renderer ?: return
        thread = RenderThread(surface, activeRenderer).also {
            it.resize(width, height)
            it.start()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        thread?.resize(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        thread?.finish()
        thread = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private class RenderThread(
        private val surfaceTexture: SurfaceTexture,
        private val renderer: GLSurfaceView.Renderer,
    ) : Thread("slot-gl") {

        private val lock = Object()
        private var renderRequested = true
        private var paused = false
        private var exiting = false
        private var width = 0
        private var height = 0
        private var sizeChanged = true

        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

        /** 0 when no delayed frame is pending. */
        private var renderDueNanos = 0L

        fun requestRender() = synchronized(lock) {
            renderRequested = true
            lock.notifyAll()
        }

        fun requestRenderDelayed(delayMs: Long) = synchronized(lock) {
            val due = System.nanoTime() + delayMs * 1_000_000L
            if (renderDueNanos == 0L || due < renderDueNanos) renderDueNanos = due
            lock.notifyAll()
        }

        fun setPaused(value: Boolean) = synchronized(lock) {
            paused = value
            if (!value) renderRequested = true
            lock.notifyAll()
        }

        fun resize(newWidth: Int, newHeight: Int) = synchronized(lock) {
            width = newWidth
            height = newHeight
            sizeChanged = true
            renderRequested = true
            lock.notifyAll()
        }

        /** Asks the thread to tear down and waits, so the SurfaceTexture outlives its EGL surface. */
        fun finish() {
            synchronized(lock) {
                exiting = true
                lock.notifyAll()
            }
            runCatching { join(JOIN_TIMEOUT_MS) }
        }

        override fun run() {
            if (!setUpEgl()) {
                tearDownEgl()
                return
            }
            renderer.onSurfaceCreated(null, null)
            try {
                while (true) {
                    var resizeTo: Pair<Int, Int>? = null
                    synchronized(lock) {
                        while (!exiting) {
                            if (!paused && renderDueNanos != 0L && System.nanoTime() >= renderDueNanos) {
                                renderRequested = true
                            }
                            if (!paused && renderRequested) break
                            val waitNanos = if (!paused && renderDueNanos != 0L) renderDueNanos - System.nanoTime() else 0L
                            if (waitNanos > 0L) {
                                lock.wait(waitNanos / 1_000_000L, (waitNanos % 1_000_000L).toInt())
                            } else {
                                lock.wait()
                            }
                        }
                        if (exiting) return
                        renderRequested = false
                        renderDueNanos = 0L
                        if (sizeChanged) {
                            sizeChanged = false
                            resizeTo = width to height
                        }
                    }
                    resizeTo?.let { (w, h) -> renderer.onSurfaceChanged(null, w, h) }
                    renderer.onDrawFrame(null)
                    // Blocks once the texture's buffer queue is full, which paces drawing to what the
                    // compositor actually consumes rather than spinning ahead of the display.
                    if (!EGL14.eglSwapBuffers(display, surface)) {
                        Log.w(TAG, "eglSwapBuffers failed: 0x${EGL14.eglGetError().toString(16)}")
                    }
                }
            } catch (_: InterruptedException) {
                // Leaving; fall through to the teardown.
            } finally {
                runCatching { (renderer as? ReleasableRenderer)?.releaseGl() }
                tearDownEgl()
            }
        }

        private fun setUpEgl(): Boolean {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return false
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false

            // Multisampled first, for clean cartridge edges; plain if the GPU offers no such config.
            val config = // 24-bit depth where offered: at 16 bits, parts a millimetre apart (the cartridge in the
            // slot's throat, the contacts) fight for the same depth and flicker as they move.
            chooseConfig(samples = 4, depth = 24) ?: chooseConfig(samples = 4, depth = 16)
                ?: chooseConfig(samples = 0, depth = 24) ?: chooseConfig(samples = 0, depth = 16) ?: return false
            context = EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0,
            )
            if (context == EGL14.EGL_NO_CONTEXT) return false
            surface = EGL14.eglCreateWindowSurface(
                display,
                config,
                surfaceTexture,
                intArrayOf(EGL14.EGL_NONE),
                0,
            )
            if (surface == EGL14.EGL_NO_SURFACE) return false
            return EGL14.eglMakeCurrent(display, surface, surface, context)
        }

        private fun chooseConfig(samples: Int, depth: Int): EGLConfig? {
            val attributes = mutableListOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, depth,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            )
            if (samples > 0) {
                attributes += listOf(EGL14.EGL_SAMPLE_BUFFERS, 1, EGL14.EGL_SAMPLES, samples)
            }
            attributes += EGL14.EGL_NONE
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val ok = EGL14.eglChooseConfig(display, attributes.toIntArray(), 0, configs, 0, 1, count, 0)
            return if (ok && count[0] > 0) configs[0] else null
        }

        private fun tearDownEgl() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            surface = EGL14.EGL_NO_SURFACE
            context = EGL14.EGL_NO_CONTEXT
            display = EGL14.EGL_NO_DISPLAY
        }
    }

    private companion object {
        const val TAG = "GLTextureView"
        const val JOIN_TIMEOUT_MS = 500L
    }
}

/** A renderer that owns GL objects to free on the render thread before its context goes away. */
interface ReleasableRenderer {
    fun releaseGl()
}
