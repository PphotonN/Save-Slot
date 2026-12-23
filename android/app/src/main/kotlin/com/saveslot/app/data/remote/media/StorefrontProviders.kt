package com.saveslot.app.data.remote.media

import com.saveslot.app.core.coroutines.suspendRunCatching
import androidx.collection.LruCache
import com.saveslot.app.core.net.HttpClient
import com.saveslot.app.core.net.asArray
import com.saveslot.app.core.net.asBoolean
import com.saveslot.app.core.net.asString
import com.saveslot.app.core.net.get
import com.saveslot.app.core.text.PlatformNames
import com.saveslot.app.core.text.cleanTitleForMedia
import com.saveslot.app.core.text.normalizeLoose
import com.saveslot.app.core.text.titleMatcherOf
import com.saveslot.app.data.remote.SourceStatusTracker
import com.saveslot.app.data.remote.wikidata.urlEncoded
import com.saveslot.app.domain.model.DataSource
import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.SourceStatus
import com.saveslot.app.domain.model.Trailer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Steam store lookups for PC releases.
 *
 * Steam has no public id-by-name endpoint, so the app searches the storefront and scores results
 * against the game's titles. Once an app id is known, artwork comes straight off the CDN.
 */
class SteamProvider(
    private val httpClient: HttpClient,
    private val imageProbe: ImageProbe,
    private val statusTracker: SourceStatusTracker,
) {

    private val appIdCache = LruCache<String, String>(128)

    private companion object {
        const val MAX_TRAILERS = 6
        const val MAX_DESCRIPTION = 1_800

        private val BLOCK_TAGS = Regex("(?i)<\\s*(br|/p|/li|/h\\d)\\s*/?>")
        private val ANY_TAG = Regex("<[^>]+>")

        /** Store descriptions are HTML with images and headings; keep the prose and paragraphs. */
        fun htmlToText(html: String): String =
            androidx.core.text.HtmlCompat.fromHtml(
                html.replace(BLOCK_TAGS, "\n").replace(Regex("(?i)<img[^>]*>"), ""),
                androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY,
            ).toString()
                .replace(ANY_TAG, "")
                .replace(Regex("[ \\t\u00A0]+"), " ")
                .replace(Regex("\\n\\s*\\n+"), "\n\n")
                .trim()
    }
    private val appIdLock = Mutex()

    suspend fun resolveAppId(game: Game, platform: String): String? {
        if (!PlatformNames.isPc(platform)) return null
        game.steamAppId?.let { return it }
        val key = normalizeLoose(game.originalTitle.ifEmpty { game.title })
        appIdCache[key]?.let { return it }

        return appIdLock.withLock {
            appIdCache[key]?.let { return@withLock it }
            statusTracker.set(DataSource.Steam, SourceStatus.Loading)
            val payload = suspendRunCatching {
                val term = cleanTitleForMedia(game.originalTitle.ifEmpty { game.title }).urlEncoded()
                httpClient.getJson(
                    "https://store.steampowered.com/api/storesearch/?term=$term&l=english&cc=us",
                    timeoutMillis = 1_900,
                )
            }.getOrNull()
            if (payload == null) {
                statusTracker.clearLoading(DataSource.Steam)
                return@withLock null
            }
            val matcher = titleMatcherOf(
                title = game.title,
                originalTitle = game.originalTitle,
                aliases = game.aliases,
                year = game.year,
                activePlatform = platform,
            )
            // Only the game's own listing counts; see TitleMatcher.storefrontMatch. The store's
            // relevance order breaks ties between equally good names.
            val resolved = payload["items"].asArray.mapNotNull { item ->
                val id = item["id"].asString ?: return@mapNotNull null
                val name = item["name"].asString ?: return@mapNotNull null
                (id to matcher.storefrontMatch(name)).takeIf { it.second > 0 }
            }.maxByOrNull { it.second }?.first
            if (resolved != null) {
                appIdCache.put(key, resolved)
                statusTracker.set(DataSource.Steam, SourceStatus.Online)
            } else {
                statusTracker.clearLoading(DataSource.Steam)
            }
            resolved
        }
    }

    /** Steam's vertical "library capsule" is the closest thing it has to box art. */
    suspend fun boxArt(game: Game, platform: String): String? {
        val appId = resolveAppId(game, platform) ?: return null
        statusTracker.set(DataSource.Steam, SourceStatus.Loading)
        val id = appId.urlEncoded()
        val candidates = listOf(
            "https://cdn.cloudflare.steamstatic.com/steam/apps/$id/library_600x900.jpg",
            "https://cdn.cloudflare.steamstatic.com/steam/apps/$id/library_600x900_2x.jpg",
            "https://cdn.akamai.steamstatic.com/steam/apps/$id/library_600x900.jpg",
            "https://cdn.akamai.steamstatic.com/steam/apps/$id/library_600x900_2x.jpg",
        )
        val found = imageProbe.firstMatching(
            urls = candidates,
            timeoutMillis = 1_500,
            batchSize = 2,
            validator = { it.tallerThanWideBy(1.2) },
        )
        if (found != null) statusTracker.set(DataSource.Steam, SourceStatus.Online)
        else statusTracker.clearLoading(DataSource.Steam)
        return found
    }

    /**
     * The store's description, in Ukrainian where the publisher provided one (Steam falls back to
     * English otherwise), as plain text.
     */
    suspend fun description(game: Game): String? {
        val pc = game.platforms.firstOrNull { PlatformNames.isPc(it) }
            ?: if (game.steamAppId != null) "Windows" else return null
        val appId = resolveAppId(game, pc) ?: return null
        val payload = httpClient.getJson(
            "https://store.steampowered.com/api/appdetails?appids=${appId.urlEncoded()}" +
                "&filters=basic&l=ukrainian&cc=ua",
            timeoutMillis = 4_000,
        )
        val data = payload[appId]["data"]
        val about = htmlToText(data["about_the_game"].asString.orEmpty())
        val short = htmlToText(data["short_description"].asString.orEmpty())
        return (if (about.length > short.length) about else short)
            .take(MAX_DESCRIPTION)
            .takeIf { it.isNotBlank() }
    }

    /**
     * The game's store trailers, highlighted ones first.
     *
     * Steam serves trailers as adaptive streams now (HLS and DASH); older entries also list
     * progressive MP4/WebM files, kept as a fallback. Only the URLs are fetched — the player streams.
     */
    suspend fun trailers(game: Game): List<Trailer> {
        // Trailers are the same for every release, so any PC version of the game will do.
        val pc = game.platforms.firstOrNull { PlatformNames.isPc(it) }
            ?: if (game.steamAppId != null) "Windows" else return emptyList()
        val appId = resolveAppId(game, pc) ?: return emptyList()
        return suspendRunCatching {
            val payload = httpClient.getJson(
                "https://store.steampowered.com/api/appdetails?appids=${appId.urlEncoded()}" +
                    "&filters=movies&l=english&cc=us",
                timeoutMillis = 4_000,
            )
            payload[appId]["data"]["movies"].asArray
                .sortedByDescending { it["highlight"].asBoolean }
                .mapNotNull { movie ->
                    val stream = movie["hls_h264"].asString
                        ?: movie["dash_h264"].asString
                        ?: movie["mp4"]["max"].asString
                        ?: movie["mp4"]["480"].asString
                        ?: movie["webm"]["max"].asString
                        ?: return@mapNotNull null
                    Trailer(
                        title = movie["name"].asString.orEmpty(),
                        thumbnailUrl = movie["thumbnail"].asString,
                        streamUrl = stream,
                    )
                }
                .take(MAX_TRAILERS)
        }.getOrDefault(emptyList())
    }

    suspend fun screenshots(game: Game, platform: String): List<String> {
        val appId = resolveAppId(game, platform) ?: return emptyList()
        statusTracker.set(DataSource.Steam, SourceStatus.Loading)
        return suspendRunCatching {
            val payload = httpClient.getJson(
                // Only the screenshots block: the full app card is tens of kilobytes and timed out
                // on mobile networks, leaving the gallery empty.
                "https://store.steampowered.com/api/appdetails?appids=${appId.urlEncoded()}" +
                    "&filters=screenshots&l=english&cc=us",
                timeoutMillis = 4_500,
            )
            val urls = payload[appId]["data"]["screenshots"].asArray
                .mapNotNull { it["path_full"].asString ?: it["path_thumbnail"].asString }
                .take(8)
            if (urls.isNotEmpty()) statusTracker.set(DataSource.Steam, SourceStatus.Online)
            else statusTracker.clearLoading(DataSource.Steam)
            urls
        }.getOrElse {
            statusTracker.set(DataSource.Steam, SourceStatus.Error)
            emptyList()
        }
    }
}

/**
 * GOG catalogue lookups: a second opinion on PC artwork, and often the only source of a vertical
 * cover for older DOS and Windows games Steam never carried.
 */
class GogProvider(
    private val httpClient: HttpClient,
    private val imageProbe: ImageProbe,
    private val statusTracker: SourceStatusTracker,
) {

    private val catalogCache = LruCache<String, JsonObject>(128)
    private val catalogLock = Mutex()

    private suspend fun catalogRecord(game: Game, platform: String): JsonObject? {
        if (!PlatformNames.isPc(platform)) return null
        val key = normalizeLoose(game.originalTitle.ifEmpty { game.title })
        catalogCache[key]?.let { return it }

        return catalogLock.withLock {
            catalogCache[key]?.let { return@withLock it }
            statusTracker.set(DataSource.Gog, SourceStatus.Loading)
            val title = cleanTitleForMedia(game.originalTitle.ifEmpty { game.title })
            val payload = suspendRunCatching {
                httpClient.getJson(
                    "https://catalog.gog.com/v1/catalog?query=like:${title.urlEncoded()}" +
                        "&limit=12&countryCode=US&locale=en-US&currencyCode=USD",
                    timeoutMillis = 2_400,
                )
            }.getOrNull()
            if (payload == null) {
                statusTracker.set(DataSource.Gog, SourceStatus.Error)
                return@withLock null
            }
            val matcher = titleMatcherOf(
                title = game.title,
                originalTitle = game.originalTitle,
                aliases = game.aliases,
                year = game.year,
                activePlatform = platform,
            )
            // The endpoint's result key has changed names over time; accept any of them.
            val products = listOf("products", "items", "results")
                .firstNotNullOfOrNull { payload[it]?.asArray?.takeIf { list -> list.isNotEmpty() } }
                .orEmpty()

            val best = products.mapNotNull { product ->
                val productTitle = product["title"].asString
                    ?: product["name"].asString
                    ?: product["productTitle"].asString
                    ?: return@mapNotNull null
                (product to matcher.storefrontMatch(productTitle)).takeIf { it.second > 0 }
            }.maxByOrNull { it.second }?.first as? JsonObject
            if (best != null) {
                catalogCache.put(key, best)
                statusTracker.set(DataSource.Gog, SourceStatus.Online)
            } else {
                statusTracker.clearLoading(DataSource.Gog)
            }
            best
        }
    }

    suspend fun boxArt(game: Game, platform: String): String? {
        val product = catalogRecord(game, platform) ?: return null
        val candidates = listOf(
            product["coverVertical"], product["cover_vertical"],
            product["images"]["vertical"], product["images"]["coverVertical"],
            product["image"], product["cover"],
        ).mapNotNull { normalizeImageUrl(it.asString) }.distinct()
        return imageProbe.firstMatching(
            urls = candidates,
            timeoutMillis = 1_500,
            batchSize = 2,
            validator = { it.tallerThanWideBy(1.14) },
        )
    }

    suspend fun screenshots(game: Game, platform: String): List<String> {
        if (!PlatformNames.isPc(platform)) return emptyList()
        val product = catalogRecord(game, platform) ?: return emptyList()
        val candidates = listOf("screenshots", "gallery", "media", "images")
            .flatMap { collectImageUrls(product[it]) }
            .distinct()
            // Vertical covers and logos live in the same blobs; only wide art is a screenshot.
            .filterNot { COVER_ARTIFACT.containsMatchIn(it) }
            .take(24)
        val found = imageProbe.allMatching(
            urls = candidates,
            limit = 6,
            timeoutMillis = 1_400,
            batchSize = 4,
            validator = { it.widerThanTallBy(1.10) },
        )
        if (found.isNotEmpty()) statusTracker.set(DataSource.Gog, SourceStatus.Online)
        return found
    }

    private companion object {
        val COVER_ARTIFACT = Regex("(cover|logo|icon|product_card|vertical)", RegexOption.IGNORE_CASE)

        /**
         * GOG returns protocol-relative URLs and a `{formatter}` placeholder that has to be
         * substituted with a named size before the CDN will serve the image.
         */
        fun normalizeImageUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            var value = url.trim()
            if (value.startsWith("//")) value = "https:$value"
            value = value.replace("{formatter}", "product_card_v2_mobile_slider_639")
            return value.takeIf { Regex("^https?:", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        }

        /** Walks a nested JSON blob for anything that looks like an image URL. */
        fun collectImageUrls(value: JsonElement?, depth: Int = 0): List<String> {
            if (value == null || depth > 3) return emptyList()
            return when (value) {
                is kotlinx.serialization.json.JsonPrimitive ->
                    listOfNotNull(normalizeImageUrl(value.content))
                is kotlinx.serialization.json.JsonArray ->
                    value.flatMap { collectImageUrls(it, depth + 1) }
                is JsonObject -> value.entries
                    .filter { Regex("(screen|gallery|background|hero|image|media)", RegexOption.IGNORE_CASE)
                        .containsMatchIn(it.key) }
                    .flatMap { collectImageUrls(it.value, depth + 1) }
                else -> emptyList()
            }
        }
    }
}

class SteamBoxArtProvider(private val steam: SteamProvider) : BoxArtProvider {
    override val id = "steam"
    override val timeoutMillis = 2_700L
    override fun supports(game: Game, platform: String) = PlatformNames.isPc(platform)
    override suspend fun boxArt(game: Game, platform: String) = steam.boxArt(game, platform)
}

class SteamScreenshotProvider(private val steam: SteamProvider) : ScreenshotProvider {
    override val id = "steam"
    // App-id lookup plus the screenshots request.
    override val timeoutMillis = 7_000L
    override fun supports(game: Game, platform: String) = PlatformNames.isPc(platform)
    override suspend fun screenshots(game: Game, platform: String) = steam.screenshots(game, platform)
}

class GogBoxArtProvider(private val gog: GogProvider) : BoxArtProvider {
    override val id = "gog"
    override val timeoutMillis = 3_600L
    override fun supports(game: Game, platform: String) = PlatformNames.isPc(platform)
    override suspend fun boxArt(game: Game, platform: String) = gog.boxArt(game, platform)
}

class GogScreenshotProvider(private val gog: GogProvider) : ScreenshotProvider {
    override val id = "gog"
    override val timeoutMillis = 3_600L
    override fun supports(game: Game, platform: String) = PlatformNames.isPc(platform)
    override suspend fun screenshots(game: Game, platform: String) = gog.screenshots(game, platform)
}
