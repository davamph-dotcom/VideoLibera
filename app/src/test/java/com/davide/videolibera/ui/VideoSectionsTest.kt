package com.davide.videolibera.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sezioni v2.6.0: "Cosa vuoi fare?" una sezione alla volta,
 * Converti prima schermata, poi Editor/Karaoke/Scarica e Storie
 * conservata. Nessun Android richiesto.
 */
class VideoSectionsTest {

    @Test fun sectionOrderKeepsExistingStorie() {
        assertEquals(
            listOf("Converti", "Editor", "Karaoke", "Scarica", "Storie"),
            Tab.entries.map { it.label },
        )
    }

    @Test fun convertiIsFirstAndPrimary() {
        assertEquals(Tab.CONVERTI, Tab.entries.first())
        assertEquals(Tab.CONVERTI, videoPrimaryTab())
    }

    @Test fun hintsPresentForEverySection() {
        Tab.entries.forEach { tab ->
            assertTrue(videoSectionHint(tab).isNotBlank())
            assertTrue(videoSectionHint(tab).startsWith(tab.label))
        }
    }
}
