package com.saveslot.app.data.repository

import com.saveslot.app.domain.model.Game
import com.saveslot.app.domain.model.MediaRecord
import org.junit.Assert.assertEquals
import org.junit.Test

class MergeGameTest {

    private val cached = Game(
        id = "Q1",
        title = "Game",
        description = "A long, full article lead that was fetched on the detail page.",
        platforms = listOf("Windows", "PlayStation 4"),
        selectedPlatform = "PlayStation 4",
        mediaByPlatform = mapOf(
            "PlayStation 4" to MediaRecord(platform = "PlayStation 4", boxArt = "cover.jpg", boxArtResolved = true, boxArtCheckedAt = 10),
        ),
    )

    private val fresh = Game(
        id = "Q1",
        title = "Game (renamed upstream)",
        description = "Short extract.",
        platforms = listOf("Windows", "PlayStation 4"),
    )

    @Test
    fun `fresh facts keep resolved artwork, selection and the longer description`() {
        val merged = GameRepository.mergeGame(cached = cached, fresh = fresh)
        assertEquals("Game (renamed upstream)", merged.title)
        assertEquals(cached.description, merged.description)
        assertEquals("PlayStation 4", merged.selectedPlatform)
        assertEquals("cover.jpg", merged.verifiedCover)
    }

    @Test
    fun `a selection the fresh platform list no longer has is dropped`() {
        val merged = GameRepository.mergeGame(cached = cached, fresh = fresh.copy(platforms = listOf("Windows")))
        assertEquals("Windows", merged.activePlatform)
    }
}
