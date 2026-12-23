package com.saveslot.app.data.remote.media

import com.saveslot.app.core.text.cleanTitleForMedia
import com.saveslot.app.core.text.normalizeLoose
import com.saveslot.app.data.remote.SourceStatusTracker
import com.saveslot.app.data.remote.wikidata.urlEncoded
import com.saveslot.app.domain.model.DataSource
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.SourceStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Libretro thumbnail archive: the best source of authentic console box art and in-game shots.
 *
 * Which images exist is known from the bundled [LibretroIndex], so a lookup is a local search and
 * then one or two image requests, not dozens of guessed file names.
 */
class LibretroProvider(
    private val index: LibretroIndex,
    private val imageProbe: ImageProbe,
    private val statusTracker: SourceStatusTracker,
) {

    fun systemFor(platform: String): String? = SYSTEMS[normalizePlatformKey(platform)]

    suspend fun boxArt(game: Game, platform: String): String? =
        // The folder is box art by construction, and boxes come in every shape: portrait for disc
        // systems, square for the Game Boy Advance, landscape for the SNES and N64.
        image(game, platform, FOLDER_BOXART, LibretroIndex.BOX_ART) { it.isBoxShaped() }

    /** A gameplay shot, or the title screen when the archive has nothing better. */
    suspend fun screenshots(game: Game, platform: String): List<String> = listOfNotNull(
        image(game, platform, FOLDER_SNAP, LibretroIndex.SNAP) { it.widerThanTallBy(0.6) }
            ?: image(game, platform, FOLDER_TITLE, LibretroIndex.TITLE_SCREEN) { it.widerThanTallBy(0.6) },
    )

    private suspend fun image(
        game: Game,
        platform: String,
        folder: String,
        flag: Int,
        accept: (ImageMeta) -> Boolean,
    ): String? {
        val system = systemFor(platform) ?: return null
        val names = withContext(Dispatchers.Default) {
            index.system(system)?.find(titlesOf(game), flag).orEmpty()
        }
        for (entry in names.take(MAX_ATTEMPTS)) {
            val url = imageUrl(system, folder, entry.name)
            if (accept(imageProbe.probe(url, timeoutMillis = 2_500))) {
                statusTracker.set(DataSource.Libretro, SourceStatus.Online)
                return url
            }
        }
        return null
    }

    companion object {
        private const val FOLDER_BOXART = "Named_Boxarts"
        private const val FOLDER_SNAP = "Named_Snaps"
        private const val FOLDER_TITLE = "Named_Titles"
        private const val MAX_ATTEMPTS = 3

        fun titlesOf(game: Game): List<String> =
            (listOf(game.originalTitle, game.title) + game.aliases).map(::cleanTitleForMedia)

        fun imageUrl(system: String, folder: String, name: String): String =
            "https://raw.githubusercontent.com/libretro-thumbnails/${system.replace(' ', '_')}" +
                "/master/$folder/${name.urlEncoded()}.png"

        /** Strips vendor prefixes so "Sony PlayStation 2" and "PlayStation 2" share a key. */
        fun normalizePlatformKey(platform: String): String =
            normalizeLoose(platform)
                .removePrefix("sony ")
                .removePrefix("microsoft ")
                .trim()

        /** Canonical platform name -> Libretro system folder. */
        private val SYSTEMS: Map<String, String> = mapOf(
            "nintendo entertainment system" to "Nintendo - Nintendo Entertainment System",
            "nes" to "Nintendo - Nintendo Entertainment System",
            "super nintendo entertainment system" to "Nintendo - Super Nintendo Entertainment System",
            "super nintendo" to "Nintendo - Super Nintendo Entertainment System",
            "snes" to "Nintendo - Super Nintendo Entertainment System",
            "nintendo 64" to "Nintendo - Nintendo 64",
            "game boy" to "Nintendo - Game Boy",
            "game boy color" to "Nintendo - Game Boy Color",
            "game boy advance" to "Nintendo - Game Boy Advance",
            "nintendo ds" to "Nintendo - Nintendo DS",
            "nintendo dsi" to "Nintendo - Nintendo DS",
            "nintendo 3ds" to "Nintendo - Nintendo 3DS",
            "gamecube" to "Nintendo - GameCube",
            "nintendo gamecube" to "Nintendo - GameCube",
            "wii" to "Nintendo - Wii",
            "wii u" to "Nintendo - Wii U",
            "virtual boy" to "Nintendo - Virtual Boy",
            "playstation" to "Sony - PlayStation",
            "playstation 2" to "Sony - PlayStation 2",
            "playstation 3" to "Sony - PlayStation 3",
            "playstation 4" to "Sony - PlayStation 4",
            "playstation portable" to "Sony - PlayStation Portable",
            "psp" to "Sony - PlayStation Portable",
            "playstation vita" to "Sony - PlayStation Vita",
            "xbox" to "Microsoft - Xbox",
            "xbox 360" to "Microsoft - Xbox 360",
            "mega drive" to "Sega - Mega Drive - Genesis",
            "sega genesis" to "Sega - Mega Drive - Genesis",
            "genesis" to "Sega - Mega Drive - Genesis",
            "sega saturn" to "Sega - Saturn",
            "saturn" to "Sega - Saturn",
            "dreamcast" to "Sega - Dreamcast",
            "game gear" to "Sega - Game Gear",
            "sega master system" to "Sega - Master System - Mark III",
            "master system" to "Sega - Master System - Mark III",
            "pc engine" to "NEC - PC Engine - TurboGrafx 16",
            "turbografx-16" to "NEC - PC Engine - TurboGrafx 16",
            "neo geo" to "SNK - Neo Geo",
            "neo geo pocket" to "SNK - Neo Geo Pocket",
            "neo geo pocket color" to "SNK - Neo Geo Pocket Color",
            "atari 2600" to "Atari - 2600",
            "atari 7800" to "Atari - 7800",
            "atari lynx" to "Atari - Lynx",
            "jaguar" to "Atari - Jaguar",
            "commodore 64" to "Commodore - 64",
            "amiga" to "Commodore - Amiga",
            "msx" to "Microsoft - MSX",
            "zx spectrum" to "Sinclair - ZX Spectrum",
            "dos" to "DOS",
            "arcade" to "MAME",
        )
    }
}

class LibretroBoxArtProvider(private val libretro: LibretroProvider) : BoxArtProvider {
    override val id = "libretro"
    override val timeoutMillis = 8_000L
    override fun supports(game: Game, platform: String) = libretro.systemFor(platform) != null
    override suspend fun boxArt(game: Game, platform: String) = libretro.boxArt(game, platform)
}

class LibretroScreenshotProvider(private val libretro: LibretroProvider) : ScreenshotProvider {
    override val id = "libretro"
    override val timeoutMillis = 8_000L
    override fun supports(game: Game, platform: String) = libretro.systemFor(platform) != null
    override suspend fun screenshots(game: Game, platform: String) = libretro.screenshots(game, platform)
}
