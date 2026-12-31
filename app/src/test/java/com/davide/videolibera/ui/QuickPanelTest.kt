package com.davide.videolibera.ui

import com.davide.videolibera.ui.theme.BackgroundStyle
import com.davide.videolibera.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Logica pura pannello rapido v2.5.0: ordine tema, hint, trascino. */
class QuickPanelTest {

    @Test fun themeOrderMatchesPreview() {
        assertEquals(
            listOf(ThemeMode.CHIARO, ThemeMode.SCURO, ThemeMode.SISTEMA),
            QuickPanelLogic.themeOrder,
        )
        // Tutti i temi presenti una sola volta.
        assertEquals(ThemeMode.entries.toSet(),
            QuickPanelLogic.themeOrder.toSet())
    }

    @Test fun hintOnceOnly() {
        assertEquals("quick_panel_hint_seen", QuickPanelLogic.HINT_KEY)
        assertTrue(QuickPanelLogic.shouldShowHint(seen = false))
        assertFalse(QuickPanelLogic.shouldShowHint(seen = true))
    }

    @Test fun dragDismissThreshold() {
        assertFalse(QuickPanelLogic.shouldDismissOnDrag(0f))
        assertFalse(QuickPanelLogic.shouldDismissOnDrag(
            QuickPanelLogic.DISMISS_DRAG_PX))
        assertTrue(QuickPanelLogic.shouldDismissOnDrag(
            QuickPanelLogic.DISMISS_DRAG_PX + 1f))
        assertFalse(QuickPanelLogic.shouldDismissOnDrag(-50f))
    }

    @Test fun shortBackgroundLabelsWhole() {
        // Etichette corte intere, mai tagliate a meta' parola.
        assertEquals("Minimale", QuickPanelLogic
            .shortBackgroundLabel(BackgroundStyle.MINIMALE))
        assertEquals("Cerchi", QuickPanelLogic
            .shortBackgroundLabel(BackgroundStyle.CERCHI))
        assertEquals("Tech", QuickPanelLogic
            .shortBackgroundLabel(BackgroundStyle.TECH))
        assertEquals("PS2", QuickPanelLogic
            .shortBackgroundLabel(BackgroundStyle.PS2NERD))
        BackgroundStyle.entries.forEach {
            assertFalse(QuickPanelLogic.shortBackgroundLabel(it)
                .contains(" "))
        }
    }
}
