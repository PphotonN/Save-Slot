package com.saveslot.app.data.remote.media

import java.io.InputStream
import java.text.Normalizer
import java.util.zip.GZIPInputStream

/**
 * What the Libretro thumbnail archive holds, shipped with the app.
 *
 * Built by `tools/build_libretro_index.py`. Asking GitHub for these listings at run time did not
 * work: one console's listing is megabytes, they are limited to 60 requests an hour, and a search
 * for a console's games timed out on them and showed other systems' covers instead.
 */
class LibretroIndex(private val open: () -> InputStream) {

    /** One archive name and which folders have an image under it. */
    data class Entry(val name: String, val flags: Int)

    class System(entries: List<Entry>) {
        private val byKey: Map<String, List<Entry>> = entries.groupBy { archiveKey(it.name) }

        /**
         * The archive names that are this game, best first; empty when none certainly is.
         *
         * [titles] are tried in order (original title, title, aliases), each in full before any
         * looser reading of it:
         *  1. the same name;
         *  2. the archive's longer name, "Need for Speed - Carbon - Own the City" for "Need for
         *     Speed: Carbon", but only when a single game continues the title: "Pirates of the
         *     Caribbean" could be either of two boxes, and a wrong box is worse than none;
         *  3. the archive's shorter name, "Donkey Kong Country 3" for "Donkey Kong Country 3:
         *     Dixie Kong's Double Trouble!", but only when it keeps a number: "Castlevania" is
         *     not "Castlevania: Aria of Sorrow".
         */
        fun find(titles: List<String>, flag: Int): List<Entry> {
            val names = titles.filter { it.isNotBlank() }.distinct()
            for (title in names) pick(byKey[archiveKey(title)], flag)?.let { return it }
            for (title in names) {
                val key = archiveKey(title)
                // A one-word title is the start of too many unrelated names.
                if (key.count { it == ' ' } < 1) continue
                val longer = byKey.keys.filter { it.startsWith("$key ") && numbers(it) == numbers(key) }
                longer.singleOrNull()?.let { only -> pick(byKey[only], flag)?.let { return it } }
            }
            for (title in names) {
                val base = SUBTITLE.find(title)?.groupValues?.get(1) ?: continue
                val key = archiveKey(base)
                if (numbers(key).isEmpty()) continue
                pick(byKey[key], flag)?.let { return it }
            }
            return emptyList()
        }

        private fun pick(entries: List<Entry>?, flag: Int): List<Entry>? =
            entries?.filter { it.flags and flag != 0 }
                ?.sortedByDescending { releasePreference(it.name) }
                ?.takeIf { it.isNotEmpty() }
    }

    private val loaded = object : LinkedHashMap<String, System?>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, System?>?) = size > MAX_LOADED
    }

    /** The named system's listing, or null when the archive has none. Reads the asset: not for the main thread. */
    @Synchronized
    fun system(name: String): System? {
        if (name in loaded) return loaded[name]
        val entries = ArrayList<Entry>()
        GZIPInputStream(open()).bufferedReader(Charsets.UTF_8).useLines { lines ->
            var inside = false
            for (line in lines) {
                if (line.startsWith("#")) {
                    if (inside) break
                    inside = line.length == name.length + 1 && line.endsWith(name)
                } else if (inside && line.length > 1) {
                    entries += Entry(line.substring(1), line[0] - '0')
                }
            }
        }
        return (if (entries.isEmpty()) null else System(entries)).also { loaded[name] = it }
    }

    companion object {
        const val BOX_ART = 1
        const val SNAP = 2
        const val TITLE_SCREEN = 4
        private const val MAX_LOADED = 6

        private val TAGS = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
        /** Re-release lines whose name is only a prefix to the game's own. */
        private val REISSUE = Regex("^(Classic NES Series|NES Classics|Famicom Mini)( \\d+)? - ", RegexOption.IGNORE_CASE)
        private val MARKS = Regex("\\p{Mn}+")
        private val APOSTROPHES = Regex("['’‘`´]")
        private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
        private val ARTICLES = setOf("the", "a", "an")
        private val SUBTITLE = Regex("^(.{3,}?)\\s*(?::|\\s[-–—])\\s+.+$")
        private val ROMAN = mapOf(
            "ii" to "2", "iii" to "3", "iv" to "4", "v" to "5", "vi" to "6", "vii" to "7",
            "viii" to "8", "ix" to "9", "x" to "10", "xi" to "11", "xii" to "12", "xiii" to "13",
        )

        /**
         * A name reduced to what identifies the game, the same for the archive's spelling and
         * everyone else's: no region tags, articles ("Sims 2, The"), accents or punctuation, "&"
         * as "and", Roman numerals as digits.
         */
        fun archiveKey(name: String): String {
            val plain = name.replace(TAGS, " ").trim().replace(REISSUE, "")
                .replace("&", " and ").replace(" _ ", " and ").replace(APOSTROPHES, "")
            val words = Normalizer.normalize(plain, Normalizer.Form.NFD).replace(MARKS, "")
                .lowercase().split(SEPARATORS)
                .filter { it.isNotEmpty() && it !in ARTICLES }
            // A name can be nothing but articles and symbols; keep it distinct rather than empty.
            return words.joinToString(" ") { ROMAN[it] ?: it }.ifEmpty { name.lowercase() }
        }

        private fun numbers(key: String): List<String> = key.split(' ').filter { word -> word.all { it.isDigit() } }

        /** Which release's box to prefer: western before Japanese, first print before re-release. */
        fun releasePreference(name: String): Int {
            var score = when {
                name.contains("(USA") || name.contains("USA)") -> 12
                name.contains("(World") -> 10
                name.contains("(Europe") || name.contains("Europe)") -> 8
                name.contains("(Japan") -> -6
                else -> 0
            }
            if (REISSUE.containsMatchIn(name)) score -= 3
            if (name.contains("Virtual Console") || name.contains("Switch Online")) score -= 4
            if (name.contains("(Rev") || name.contains("(Alt")) score -= 1
            if (Regex("\\((Disc|Disk|Side) [2-9B-Z]").containsMatchIn(name)) score -= 2
            return score
        }
    }
}
