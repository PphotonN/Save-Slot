package com.saveslot.app.core.text

import org.junit.Assert.assertEquals
import org.junit.Test

class StorefrontMatchTest {

    private fun matcher(title: String, year: Int? = null, platform: String = "Windows") =
        titleMatcherOf(title = title, originalTitle = title, aliases = emptyList(), year = year, activePlatform = platform)

    @Test
    fun `exact name is the strongest match`() {
        assertEquals(2, matcher("Into the Breach").storefrontMatch("Into the Breach"))
    }

    @Test
    fun `another game sharing the title prefix is rejected`() {
        val silentHill = matcher("Silent Hill", year = 1999)
        assertEquals(0, silentHill.storefrontMatch("SILENT HILL f"))
        assertEquals(0, silentHill.storefrontMatch("Silent Hill: Origins"))
        assertEquals(0, silentHill.storefrontMatch("Silent Hill Homecoming"))
        assertEquals(0, silentHill.storefrontMatch("Silent Hill 2"))
    }

    @Test
    fun `edition markers and trademark symbols are tolerated`() {
        assertEquals(1, matcher("Dead Space").storefrontMatch("Dead Space™ Remastered"))
        assertEquals(1, matcher("The Witcher 3: Wild Hunt").storefrontMatch("The Witcher® 3: Wild Hunt – Game of the Year Edition".replace("–", "-")))
        assertEquals(1, matcher("Disco Elysium").storefrontMatch("Disco Elysium - The Final Cut"))
        assertEquals(2, matcher("Baldur's Gate 3").storefrontMatch("Baldurs Gate 3"))
    }

    @Test
    fun `a listing must name the whole title`() {
        assertEquals(0, matcher("Hollow Knight: Silksong").storefrontMatch("Hollow Knight"))
    }

    @Test
    fun `a different instalment is rejected even with edition words`() {
        assertEquals(0, matcher("Mass Effect").storefrontMatch("Mass Effect 2 Deluxe Edition"))
    }
}
