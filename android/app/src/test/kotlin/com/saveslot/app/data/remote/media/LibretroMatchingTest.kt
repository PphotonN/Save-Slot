package com.saveslot.app.data.remote.media

import com.saveslot.app.data.remote.media.LibretroIndex.Companion.BOX_ART
import com.saveslot.app.data.remote.media.LibretroIndex.Companion.SNAP
import com.saveslot.app.data.remote.media.LibretroIndex.Companion.archiveKey
import com.saveslot.app.domain.model.Game
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs against the index the app ships, so a bad rebuild of it fails here too. */
class LibretroMatchingTest {

    private val index = LibretroIndex { File("src/main/assets/libretro-index.bin").inputStream() }
    private val gba = index.system("Nintendo - Game Boy Advance")!!

    private fun box(vararg titles: String) = gba.find(titles.toList(), BOX_ART).firstOrNull()?.name

    @Test
    fun `spellings of one name share a key`() {
        assertEquals(archiveKey("The Sims 2"), archiveKey("Sims 2, The (USA, Europe) (En,Fr)"))
        assertEquals(
            archiveKey("The Legend of Spyro: A New Beginning"),
            archiveKey("Legend of Spyro, The - A New Beginning (USA)"),
        )
        assertEquals(archiveKey("Pokémon Ruby"), archiveKey("Pokemon Ruby (USA)"))
        assertEquals(archiveKey("Final Fantasy IV"), archiveKey("Final Fantasy 4"))
        assertTrue(archiveKey("Mega Man 2") != archiveKey("Mega Man 3"))
        assertTrue(archiveKey("Banjo-Kazooie") != archiveKey("Banjo-Tooie"))
    }

    @Test
    fun `games that showed another system's cover find their GBA box`() {
        assertEquals("Shrek 2 (USA, Europe)", box("Shrek 2"))
        assertEquals("Cars (USA, Europe)", box("Cars"))
        assertEquals("Doom (USA, Europe)", box("Doom"))
        assertEquals("Classic NES Series - Excitebike (USA, Europe)", box("Excitebike"))
        assertEquals("Classic NES Series - Pac-Man (USA, Europe)", box("Pac-Man"))
        assertEquals("Classic NES Series - Zelda II - The Adventure of Link (USA, Europe)", box("Zelda II: The Adventure of Link"))
        assertEquals("Donkey Kong Country 3 (USA)", box("Donkey Kong Country 3: Dixie Kong's Double Trouble!"))
        assertNotNull(box("The Sims 2"))
        assertNotNull(box("Need for Speed: Carbon"))
    }

    @Test
    fun `an alias with a number does not hide the right box`() {
        assertTrue(box("Fire Emblem: The Blazing Blade", "Fire Emblem 7", "Fire Emblem")!!.startsWith("Fire Emblem ("))
    }

    @Test
    fun `an ambiguous or different game gets no box rather than a wrong one`() {
        assertNull(box("Pirates of the Caribbean"))
        assertNull(box("Castlevania: Symphony of the Night"))
        assertNull(box("Shrek 5"))
    }

    @Test
    fun `western first prints come before Japanese ones`() {
        assertEquals("Final Fantasy IV Advance (USA)", box("Final Fantasy IV Advance"))
        assertEquals("Final Fantasy IV Advance (USA)", box("Final Fantasy IV"))
    }

    @Test
    fun `other systems and folders are read from the same index`() {
        val snes = index.system("Nintendo - Super Nintendo Entertainment System")!!
        assertTrue(snes.find(listOf("Chrono Trigger"), BOX_ART).first().name.startsWith("Chrono Trigger (USA"))
        assertTrue(snes.find(listOf("Chrono Trigger"), SNAP).isNotEmpty())
        assertNull(index.system("Nintendo - Game Boy Advanc"))
    }

    @Test
    fun `titles include aliases and image urls are encoded`() {
        val game = Game(id = "Q1", title = "Гра", originalTitle = "Game (video game)", aliases = listOf("G"), platforms = emptyList())
        assertEquals(listOf("Game", "Гра", "G"), LibretroProvider.titlesOf(game))
        val url = LibretroProvider.imageUrl("Sony - PlayStation", "Named_Boxarts", "Vagrant Story (USA)")
        assertTrue(url, url.startsWith("https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation/master/Named_Boxarts/Vagrant%20Story"))
        assertTrue(' ' !in url)
    }

    @Test
    fun `platform keys ignore vendor prefixes`() {
        assertEquals("playstation 2", LibretroProvider.normalizePlatformKey("Sony PlayStation 2"))
        assertEquals("xbox 360", LibretroProvider.normalizePlatformKey("Microsoft Xbox 360"))
    }
}
