package com.saveslot.app

import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.util.DebugLogger
import com.saveslot.app.core.coroutines.suspendRunCatching
import com.saveslot.app.core.log.ArtworkEventListener
import com.saveslot.app.core.log.ImageLog
import com.saveslot.app.data.local.SaveSlotDatabase
import com.saveslot.app.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath

class SaveSlotApplication : Application(), SingletonImageLoader.Factory {

    /**
     * Manual dependency container. The graph is small and entirely constructor-injected, so a
     * hand-written container keeps the build free of annotation processing while staying just as
     * testable — tests build their own container with fakes.
     */
    lateinit var container: AppContainer
        private set

    /** Work that outlives every screen: keeping the artwork vault in step with the library. */
    private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        resetStaleMediaIfNeeded()
        container.artworkVault.syncWith(container.libraryRepository.keptGames, processScope)
        processScope.launch { findMissingCovers() }
    }

    /**
     * Looks up covers for shelf and history games that have none, one at a time and after the
     * first screen has settled. Otherwise a game whose artwork was reset by an update, or added
     * offline, would stay blank until its page is opened.
     */
    private suspend fun findMissingCovers() {
        delay(COVER_REPAIR_DELAY_MILLIS)
        for (game in container.libraryRepository.gamesWithoutCover()) {
            suspendRunCatching {
                val resolved = container.gameRepository.resolveMedia(game)
                if (resolved.verifiedCover != null) container.libraryRepository.adoptArtwork(resolved)
            }
        }
    }

    /**
     * Forgets artwork chosen under older matching rules, once per [MEDIA_RULES_VERSION].
     *
     * Version 9 ships the archive index, so lookups no longer time out and take other systems'
     * boxes, and no longer shows Commons photos, logos and screenshots as covers.
     * Version 7 asks the console archive first, alone, so an encyclopaedia image of another
     * system's release no longer wins on a console.
     * Version 6 stops taking box art from Commons search and categories (photos of cabinets,
     * shelves and people came through) and prefers western retail boxes in the Libretro index.
     * Version 5 lets the Libretro archive return square and landscape boxes (Game Boy Advance,
     * SNES, N64), which it used to reject, so a console game could be showing its PC release's
     * cover instead: everything resolved before it is looked up again.
     * Version 4 tightened the Commons category filters (see [FULL_SWEEP_BELOW]).
     * Version 2 stopped storefronts from matching other games in a series ("Silent Hill f" box art
     * on "Silent Hill"), so covers stored before it may be wrong. Collection, notes and ratings are
     * kept; only cached search data and resolved artwork go. It blocks startup, but runs once, on a
     * handful of rows, and must finish before any screen reads the cache.
     *
     * Version 3 lets Wikipedia return non-free lead images (most game covers are non-free), so
     * games cached as "no cover" are looked up again. Covers already chosen stay: they were right.
     */
    private fun resetStaleMediaIfNeeded() {
        val prefs = getSharedPreferences(MAINTENANCE_PREFS, MODE_PRIVATE)
        val stored = prefs.getInt(KEY_MEDIA_RULES, 0)
        if (stored >= MEDIA_RULES_VERSION) return
        // A fresh install has nothing stale; only an upgrade from version 1 needs the sweep.
        if (stored > 0 || getDatabasePath(SaveSlotDatabase.NAME).exists()) {
            runCatching {
                runBlocking(Dispatchers.IO) {
                    container.gameRepository.clearCache()
                    // The home screen's saved picks carry their covers too.
                    container.discoverSnapshot.clear()
                    if (stored < FULL_SWEEP_BELOW) {
                        container.libraryRepository.forgetResolvedMedia()
                    } else {
                        container.libraryRepository.forgetMissingArtwork()
                    }
                }
            }
        }
        prefs.edit().putInt(KEY_MEDIA_RULES, MEDIA_RULES_VERSION).apply()
    }

    private companion object {
        const val COVER_REPAIR_DELAY_MILLIS = 2_500L
        const val MAINTENANCE_PREFS = "maintenance"
        const val KEY_MEDIA_RULES = "media_rules_version"
        const val MEDIA_RULES_VERSION = 9

        /**
         * Versions before this one could store wrong artwork, not just miss some, so everything
         * resolved under them goes. Version 4 stopped Commons category photos (shelves of boxes,
         * file-format examples, wordmarks) passing as covers and screenshots. Version 5 let
         * console box art of every shape through, so covers taken from other releases go too.
         */
        const val FULL_SWEEP_BELOW = 9
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                // Kept games' artwork is served from the permanent vault before any cache or network.
                add(container.artworkVault.interceptor)
                // Share the app's OkHttp client so artwork requests reuse the same
                // connection pool and User-Agent the metadata APIs are called with.
                add(OkHttpNetworkFetcherFactory(callFactory = { container.httpClient.okHttp }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("artwork").toOkioPath())
                    // Browsing artwork; kept games' covers and screenshots live in the vault.
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            // Artwork tracing: our own one-line-per-event trace, plus Coil's internal log for the
            // fetch/decode detail behind a failure. See ImageLog to silence both.
            .eventListener(ArtworkEventListener())
            // Coil's own logger is verbose and synchronous; keep it to debug builds so it cannot
            // add main-thread work to a release scroll.
            .apply { if (ImageLog.enabled) logger(DebugLogger()) }
            .build()
}
