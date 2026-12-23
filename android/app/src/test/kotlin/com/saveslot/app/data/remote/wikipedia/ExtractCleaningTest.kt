package com.saveslot.app.data.remote.wikipedia

import com.saveslot.app.core.translate.DescriptionTranslator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractCleaningTest {

    @Test
    fun `footnotes go, paragraphs stay`() {
        val raw = "First  sentence.[1] More.\nSecond paragraph.[23]\n\n\nThird."
        assertEquals(
            "First sentence. More.\n\nSecond paragraph.\n\nThird.",
            WikipediaDataSource.cleanExtract(raw),
        )
    }

    @Test
    fun `long text is cut at a sentence end`() {
        val text = "One two three. Four five six. Seven eight nine ten eleven."
        assertEquals("One two three. Four five six.", WikipediaDataSource.trimAtSentence(text, 40))
    }

    @Test
    fun `short text is untouched`() {
        assertEquals("Short.", WikipediaDataSource.trimAtSentence("Short.", 40))
    }

    @Test
    fun `english descriptions are offered a translation, ukrainian ones are not`() {
        assertTrue(
            DescriptionTranslator.needsTranslation(
                "Muramasa: The Demon Blade is a 2009 action role-playing game developed by Vanillaware.",
            ),
        )
        assertFalse(
            DescriptionTranslator.needsTranslation(
                "Into the Breach — це відеогра жанру покрокової стратегії з елементами roguelike.",
            ),
        )
    }
}
