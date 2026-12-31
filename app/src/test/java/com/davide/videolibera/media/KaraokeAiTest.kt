package com.davide.videolibera.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeAiTest {

    private fun word(text: String, start: Long, end: Long,
                     prob: Float = 0.95f, seg: Int = 0) =
        LyricWord(text, start, end, prob, seg)

    @Test
    fun raggruppamentoPauseEPunteggiatura() {
        val words = listOf(
            word("Mi", 1000, 1300), word("dicevi", 1300, 1700),
            word("che", 1700, 1900), word("ti", 1900, 2100),
            word("sentivi", 2100, 2600), word("rinchiusa,", 2600, 3300),
            // pausa lunga: nuova frase
            word("poi", 5200, 5500), word("sei", 5500, 5800),
            word("arrivata", 5800, 6500), word("tu.", 6500, 7000),
            word("E", 7100, 7300), word("tutto", 7300, 7700),
            word("cambia", 7700, 8300),
        )
        val lines = groupWordsIntoLines(words)
        assertEquals(3, lines.size)
        assertEquals("Mi dicevi che ti sentivi rinchiusa,", lines[0].text)
        assertEquals(1000L, lines[0].startMs)
        assertEquals(3300L, lines[0].endMs)
        assertEquals("poi sei arrivata tu.", lines[1].text)
        assertEquals("E tutto cambia", lines[2].text)
    }

    @Test
    fun raggruppamentoConfidenzaDubbia() {
        val lines = groupWordsIntoLines(listOf(
            word("forse", 0, 400, 0.1f), word("sbagliato", 400, 900, 0.9f),
        ))
        assertEquals(1, lines.size)
        assertTrue(lines[0].dubbia)
        assertTrue(lines[0].isDubbia)
    }

    @Test
    fun lrcAvanzatoRoundTripParole() {
        val lines = listOf(LyricLine(
            startMs = 12600, text = "Mi dicevi che",
            endMs = 14200,
            words = listOf(
                word("Mi", 12600, 13400),
                word("dicevi", 13400, 14040),
                word("che", 14040, 14200),
            )))
        val lrc = toLrc(lines, "Noi", "Sammy", 0)
        assertTrue(lrc.contains("[00:12.60]<00:12.60>Mi"))
        val parsed = parseLrc(lrc)
        assertEquals(1, parsed.size)
        assertEquals("Mi dicevi che", parsed[0].text)
        assertEquals(3, parsed[0].words.size)
        assertEquals(13400L, parsed[0].words[1].startMs)
        assertEquals(14040L, parsed[0].words[1].endMs)
    }

    @Test
    fun lrcClassicoRestaCompatibile() {
        val parsed = parseLrc("[ti:X]\n[00:05.00]Prima riga\n[00:09.50]Seconda\n")
        assertEquals(2, parsed.size)
        assertEquals(5000L, parsed[0].startMs)
        assertTrue(parsed[0].words.isEmpty())
        val out = toLrc(parsed, "X", "", 0)
        assertTrue(out.contains("[00:05.00]Prima riga"))
        assertFalse(out.contains("<00:"))
    }

    @Test
    fun progettoJsonRoundTrip() {
        val json = """
            {"title":"Noi","artist":"Sammy","duration":231.1,
             "source":"trascrizione IA","model":"medium","language":"it",
             "alignment":"trascrizione","engine":"Karaoke IA test",
             "lines":[{"start":12.6,"end":14.2,"text":"Mi dicevi",
               "avg_prob":0.85,"dubbia":true,
               "words":[{"word":"Mi","start":12.6,"end":13.4,"prob":0.06},
                        {"word":"dicevi","start":13.4,"end":14.2,"prob":0.97}]}]}
        """.trimIndent()
        val p = parseKaraokeProject(json)
        assertEquals("Noi", p.title)
        assertEquals(231100L, p.durationMs)
        assertEquals(1, p.lines.size)
        assertEquals(2, p.lines[0].words.size)
        assertTrue(p.lines[0].dubbia)
        val again = parseKaraokeProject(karaokeProjectToJson(p))
        assertEquals(p.lines[0].text, again.lines[0].text)
        assertEquals(12600L, again.lines[0].words[0].startMs)
        assertEquals("trascrizione", again.alignment)
    }

    @Test
    fun timerSoloPauseSufficienti() {
        val settings = KaraokeTimerSettings(TimerPosition.SINISTRA, 0)
        // Pausa 0,8 s: niente timer.
        assertNull(karaokeTimerProgress(9500, 10000, 9200, settings))
        // Pausa lunga, 1,5 s prima dell'attacco, finestra auto 3 s.
        val p = karaokeTimerProgress(8500, 10000, 4000, settings)
        assertNotNull(p)
        assertEquals(0.5f, p!!, 0.01f)
        // Troppo presto.
        assertNull(karaokeTimerProgress(5000, 10000, 4000, settings))
        // Impulso dopo l'attacco entro 250 ms, poi sparisce.
        assertEquals(1f, karaokeTimerProgress(10100, 10000, 4000,
            settings)!!, 0.001f)
        assertNull(karaokeTimerProgress(10400, 10000, 4000, settings))
        // Posizione Nessuno: mai.
        assertNull(karaokeTimerProgress(9000, 10000, 4000,
            KaraokeTimerSettings(TimerPosition.NESSUNO, 0)))
        // Durata fissa 2 s.
        val fixed = KaraokeTimerSettings(TimerPosition.DESTRA, 2000)
        assertNull(karaokeTimerProgress(7500, 10000, 4000, fixed))
        assertEquals(0.5f, karaokeTimerProgress(9000, 10000, 4000,
            fixed)!!, 0.01f)
    }

    @Test
    fun timerPalliniContinui() {
        assertEquals(0f, timerDotFill(0f, 0), 0.001f)
        assertEquals(0.5f, timerDotFill(0.125f, 0), 0.001f)
        assertEquals(1f, timerDotFill(0.25f, 0), 0.001f)
        assertEquals(0f, timerDotFill(0.25f, 1), 0.001f)
        assertEquals(1f, timerDotFill(1f, 3), 0.001f)
        // Easing morbido: parte veloce, arriva dolce.
        assertTrue(karaokeEase(0.5f) > 0.5f)
        assertEquals(1f, karaokeEase(1f), 0.001f)
    }

    @Test
    fun correzioniEditor() {
        val line = LyricLine(10000, "parola sbagliata qui", 12000,
            words = listOf(word("parola", 10000, 10600),
                word("sbagliata", 10600, 11400), word("qui", 11400, 12000)))
        val nudged = nudgeLine(line, 300)
        assertEquals(10300L, nudged.startMs)
        assertEquals(10900L, nudged.words[1].startMs)
        // Stesso numero parole: tempi conservati.
        val fixed = replaceLineText(line, "parola corretta qui")
        assertEquals("parola corretta qui", fixed.text)
        assertEquals(10600L, fixed.words[1].startMs)
        assertFalse(fixed.dubbia)
        // Numero diverso: tempi ridistribuiti nell'intervallo.
        val split = replaceLineText(line, "una frase più lunga adesso")
        assertEquals(5, split.words.size)
        assertEquals(10000L, split.words.first().startMs)
        assertTrue(split.words.last().endMs in 11500..12500)
        // Nudge mai prima di zero.
        assertEquals(0L, nudgeLine(line, -99999).startMs)
    }

    @Test
    fun riempimentoParola() {
        val w = word("ciao", 1000, 2000)
        assertEquals(0f, wordFillFraction(w, 500), 0.001f)
        assertEquals(0.5f, wordFillFraction(w, 1500), 0.001f)
        assertEquals(1f, wordFillFraction(w, 2500), 0.001f)
    }
}
