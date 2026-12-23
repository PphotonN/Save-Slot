package com.saveslot.app.data.local

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import com.saveslot.app.core.coroutines.suspendRunCatching
import com.saveslot.app.domain.model.Game
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Permanent copies of the artwork of games the user keeps — collected or annotated.
 *
 * Coil's disk cache lives in the cache directory, which Android clears when storage runs low and
 * which evicts old entries as new games are browsed; a backlog whose covers vanish offline is not
 * a backlog. Covers and screenshots of kept games are therefore copied here, under files/, and
 * [interceptor] serves them in place of the network. Trailers are never stored.
 */
class ArtworkVault(
    private val directory: File,
    private val okHttp: () -> OkHttpClient,
) {

    /** File names present on disk, so lookups on the image pipeline never touch the disk. */
    private val present: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var indexed = false

    private val _storedBytes = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** Disk used by kept games' artwork, for the settings screen. */
    val storedBytes: kotlinx.coroutines.flow.StateFlow<Long> = _storedBytes

    private fun measure() {
        _storedBytes.value = present.sumOf { File(directory, it).length() }
    }

    fun fileFor(url: String): File? {
        if (!indexed) return null
        val name = key(url)
        return if (name in present) File(directory, name) else null
    }

    /** Serves stored artwork in place of the network for any request whose data is a stored URL. */
    val interceptor = object : Interceptor {
        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val url = chain.request.data as? String ?: return chain.proceed()
            val file = fileFor(url) ?: return chain.proceed()
            return chain.withRequest(chain.request.newBuilder().data(file).build()).proceed()
        }
    }

    /**
     * Keeps the vault in step with the library: downloads what kept games show and deletes files
     * no kept game uses any more. Runs for the life of the process.
     */
    fun syncWith(keptGames: Flow<List<Game>>, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            index()
            keptGames
                .map { games -> games.flatMap(::artworkOf).toSet() }
                .distinctUntilChanged()
                // Library writes come in bursts (snapshot refreshes while media resolves).
                .debounce(SYNC_DEBOUNCE_MILLIS)
                .collectLatest { urls -> reconcile(urls) }
        }
    }

    private fun index() {
        directory.mkdirs()
        directory.listFiles()?.forEach { file ->
            if (file.name.endsWith(TEMP_SUFFIX)) file.delete() else present += file.name
        }
        indexed = true
        measure()
    }

    private suspend fun reconcile(urls: Set<String>) {
        val wanted = urls.associateBy(::key)
        (present - wanted.keys).forEach { name ->
            File(directory, name).delete()
            present -= name
        }
        for ((name, url) in wanted) {
            if (name in present) continue
            if (download(url, name)) present += name
        }
        measure()
    }

    private suspend fun download(url: String, name: String): Boolean = withContext(Dispatchers.IO) {
        suspendRunCatching {
            val temp = File(directory, name + TEMP_SUFFIX)
            okHttp().newCall(Request.Builder().url(url).build()).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) return@use false
                val type = body.contentType()?.type
                if (type != null && type != "image") return@use false
                temp.outputStream().use { out -> body.byteStream().copyTo(out) }
                if (temp.length() == 0L) return@use false
                temp.renameTo(File(directory, name))
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val TEMP_SUFFIX = ".part"
        private const val SYNC_DEBOUNCE_MILLIS = 1_500L
        const val MAX_SCREENSHOTS_PER_GAME = 10

        /** What a kept game shows: its cover and its screenshots for the selected platform. */
        fun artworkOf(game: Game): List<String> {
            val media = game.mediaFor()
            return listOfNotNull(game.displayCover) +
                media.screenshots.take(MAX_SCREENSHOTS_PER_GAME)
        }

        fun key(url: String): String =
            MessageDigest.getInstance("SHA-1")
                .digest(url.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}
