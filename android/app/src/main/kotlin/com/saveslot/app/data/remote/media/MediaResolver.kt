package com.saveslot.app.data.remote.media

import com.saveslot.app.core.text.PlatformNames
import com.saveslot.app.domain.model.Game

/**
 * Decides which artwork source wins for a given game and platform.
 *
 * Two policies live here:
 *
 *  - **Tier order.** Sources are ordered by how likely they are to return the *right* image for the
 *    exact release, not merely any image: the ROM archive and storefronts know a specific release,
 *    while wiki search knows a franchise. Cheap sources also come first so the common case resolves
 *    in one round trip.
 *  - **Platform fallback.** A game viewed on a platform with no artwork anywhere still deserves a
 *    cover, so lookup retries against the game's other releases and records which one it used.
 */
class MediaResolver(
    private val chain: ProviderChain,
    boxArtProviders: BoxArtProviders,
    screenshotProviders: ScreenshotProviders,
) {

    /** Box art sources, grouped into tiers that run in order. */
    class BoxArtProviders(
        val libretro: BoxArtProvider,
        val steam: BoxArtProvider,
        val gog: BoxArtProvider,
        val vndb: BoxArtProvider,
        val pcGamingWiki: BoxArtProvider,
        val wikidataEntity: BoxArtProvider,
        val wikipediaUk: BoxArtProvider,
        val wikipediaEn: BoxArtProvider,
        val wikipediaOther: BoxArtProvider,
        val wikipediaArticle: BoxArtProvider,
    )

    class ScreenshotProviders(
        val libretro: ScreenshotProvider,
        val steam: ScreenshotProvider,
        val gog: ScreenshotProvider,
        val vndb: ScreenshotProvider,
        val commonsCategory: ScreenshotProvider,
        val commonsSearch: ScreenshotProvider,
        val wikipediaUk: ScreenshotProvider,
        val wikipediaEn: ScreenshotProvider,
    )

    private val boxArtTiers: List<List<BoxArtProvider>> = listOf(
        // The console archive, alone and first. It knows the exact box for this system, so on a
        // console it must not race the encyclopaedia's image (often another system's release:
        // the SNES box on a GBA port). Only systems Libretro covers take part, so PC games
        // skip straight to the storefronts.
        listOf(boxArtProviders.libretro),
        // Fast and release-accurate for PC: the storefront, and the image already on hand.
        listOf(
            boxArtProviders.steam,
            boxArtProviders.wikidataEntity,
        ),
        // Slower but still release-specific.
        listOf(
            boxArtProviders.gog,
            boxArtProviders.pcGamingWiki,
            boxArtProviders.vndb,
        ),
        // Encyclopaedic lead images: usually the cover, sometimes the wrong edition.
        listOf(
            boxArtProviders.wikipediaUk,
            boxArtProviders.wikipediaEn,
            boxArtProviders.wikipediaOther,
        ),
        // Cover images an article embeds, named as covers by the editors.
        //
        // Commons search and category browsing are deliberately not box art sources: Commons
        // holds almost no covers of commercial games (they are not free), so what those searches
        // return under a game's name is photos around it: arcade cabinets, shelves of boxes,
        // consoles, people at shows. A generated label is better than someone else's photo.
        listOf(boxArtProviders.wikipediaArticle),
    )

    private val screenshotProviderOrder: List<ScreenshotProvider> = listOf(
        screenshotProviders.libretro,
        screenshotProviders.steam,
        screenshotProviders.gog,
        screenshotProviders.vndb,
        // Images an article embeds are chosen by its editors for this game: more reliable than
        // what a Commons search or category turns up, so they come first among the wiki sources.
        screenshotProviders.wikipediaEn,
        screenshotProviders.wikipediaUk,
        screenshotProviders.commonsCategory,
        screenshotProviders.commonsSearch,
    )

    /**
     * @param patient the game page, where the user is waiting on this one game: sources get
     *   [PATIENT_TIMEOUT_SCALE]× longer than in a rail, so a slow mobile network still gets the
     *   right cover rather than a cached "none found".
     */
    suspend fun resolveBoxArt(game: Game, platform: String, patient: Boolean = false): MediaResult<String>? {
        val scale = if (patient) PATIENT_TIMEOUT_SCALE else 1f
        for (candidate in platformCandidates(game, platform)) {
            val result = chain.firstBoxArt(boxArtTiers, game, candidate, timeoutScale = scale)
            if (result != null) {
                // Note when the artwork actually belongs to a different release of the game.
                val source = if (candidate != platform) "${result.source}@$candidate" else result.source
                return result.copy(source = source)
            }
        }
        return null
    }

    suspend fun resolveScreenshots(
        game: Game,
        platform: String,
        maxItems: Int = 8,
    ): MediaResult<List<String>> {
        for (candidate in platformCandidates(game, platform)) {
            val result = chain.collectScreenshots(screenshotProviderOrder, game, candidate, maxItems)
            if (result.value.isNotEmpty()) {
                val source = if (candidate != platform) "${result.source}@$candidate" else result.source
                return result.copy(source = source)
            }
        }
        return MediaResult(emptyList(), null, platform)
    }

    /**
     * Platforms to try, in order: the one being viewed, the release the description emphasises,
     * then the rest. Deduplicated so a single-platform game costs one pass.
     */
    private fun platformCandidates(game: Game, platform: String): List<String> {
        val primary = PlatformNames.inferPrimary(game.platforms, game.description)
        return (listOf(platform, primary) + game.platforms)
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private companion object {
        const val PATIENT_TIMEOUT_SCALE = 1.75f
    }
}
