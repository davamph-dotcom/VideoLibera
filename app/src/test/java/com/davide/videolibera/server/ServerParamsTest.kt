package com.davide.videolibera.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test unitari logica pura client Server casa: mapping, URL, QR. */
class ServerParamsTest {

    // ---------- classificazione / normalizzazione URL ----------

    @Test fun classifyTailscaleIp() {
        assertEquals(ServerUrlSafety.TAILSCALE,
            classifyServerUrl("http://100.120.158.52:8790"))
        assertEquals(ServerUrlSafety.TAILSCALE,
            classifyServerUrl("100.64.0.1:8790"))
        assertEquals(ServerUrlSafety.TAILSCALE,
            classifyServerUrl("http://notebook.tail1234.ts.net:8790"))
    }

    @Test fun classifyLan() {
        assertEquals(ServerUrlSafety.LAN,
            classifyServerUrl("http://192.168.1.157:8790"))
        assertEquals(ServerUrlSafety.LAN,
            classifyServerUrl("http://10.0.0.5:8790"))
        assertEquals(ServerUrlSafety.LAN,
            classifyServerUrl("http://172.16.0.9:8790"))
        assertEquals(ServerUrlSafety.LAN,
            classifyServerUrl("http://notebook.local:8790"))
    }

    @Test fun classifyPublicAndHttps() {
        assertEquals(ServerUrlSafety.PUBLIC_HTTP,
            classifyServerUrl("http://8.8.8.8:8790"))
        assertEquals(ServerUrlSafety.PUBLIC_HTTP,
            classifyServerUrl("http://example.com:8790"))
        assertEquals(ServerUrlSafety.HTTPS,
            classifyServerUrl("https://example.com:8790"))
        // 100.x fuori da 100.64/10 non è Tailscale.
        assertEquals(ServerUrlSafety.PUBLIC_HTTP,
            classifyServerUrl("http://100.200.0.1:8790"))
    }

    @Test fun classifyInvalid() {
        assertNull(classifyServerUrl(""))
        assertNull(classifyServerUrl("   "))
    }

    @Test fun normalizeAddsSchemeAndPort() {
        assertEquals("http://192.168.1.157:8790",
            normalizeServerUrl("192.168.1.157"))
        assertEquals("http://192.168.1.157:8790",
            normalizeServerUrl("http://192.168.1.157/"))
        assertEquals("http://100.120.158.52:8790",
            normalizeServerUrl("100.120.158.52:8790"))
        // Porta esplicita rispettata, HTTPS senza porta intatta.
        assertEquals("http://192.168.1.157:9999",
            normalizeServerUrl("http://192.168.1.157:9999"))
        assertEquals("https://example.com",
            normalizeServerUrl("https://example.com"))
        assertEquals("", normalizeServerUrl("  "))
    }

    // ---------- QR ----------

    @Test fun parseQrPayload() {
        val parsed = parseServerQr(
            "videolibera://server?v=1&url=" +
                "http%3A%2F%2F192.168.1.157%3A8790&token=0123456789abcdef")
        assertNotNull(parsed)
        assertEquals("http://192.168.1.157:8790", parsed!!.first)
        assertEquals("0123456789abcdef", parsed.second)
    }

    @Test fun parseQrJsonAndRejectsOthers() {
        val parsed = parseServerQr(
            """{"url":"100.120.158.52","token":"0123456789abcdef"}""")
        assertEquals("http://100.120.158.52:8790", parsed!!.first)
        assertNull(parseServerQr("vocelibera://server?url=x&token=0123456789abcdef"))
        assertNull(parseServerQr("videolibera://server?url=x&token=short"))
        assertNull(parseServerQr("ciao"))
        assertNull(parseServerQr(null))
    }

    // ---------- mapping Converti ----------

    @Test fun mapMp4TvPreset() {
        val p = mapConvertParams(
            format = "MP4", targetW = 1920, targetH = 1080, fps = 30,
            videoKbps = 8000, audioKbps = 160,
            trimStartMs = 5_000, trimEndMs = 65_000,
            rotation = 0, fillCrop = false,
            srcDisplayW = 3840, srcDisplayH = 2160,
            presetName = "TV Box 1080p", hasAudio = true)!!
        assertEquals("mp4", p.container)
        assertEquals("h264", p.videoCodec)
        assertEquals("aac", p.audioCodec)
        assertEquals(1920, p.width); assertEquals(1080, p.height)
        assertEquals(30, p.fps)
        assertEquals(8000, p.videoBitrateKbps)
        assertEquals(160, p.audioBitrateKbps)
        assertEquals(5_000L, p.trimStartMs)
        assertEquals(65_000L, p.trimEndMs)
        assertEquals(0, p.rotate)
        assertNull(p.crop)
        assertEquals("TV Box 1080p", p.presetName)
        // Chiavi protocollo complete.
        assertEquals(
            setOf("container", "videoCodec", "audioCodec", "width",
                "height", "fps", "videoBitrateKbps", "audioBitrateKbps",
                "trimStartMs", "trimEndMs", "rotate", "crop", "presetName"),
            p.toMap().keys)
    }

    @Test fun mapHevcWebmAndNoAudio() {
        val hevc = mapConvertParams("MP4 HEVC", 1280, 720, 25, 4000, 128,
            0, 0, 90, false, 720, 1280, null, hasAudio = false)!!
        assertEquals("hevc", hevc.videoCodec)
        assertNull(hevc.audioCodec)
        assertNull(hevc.audioBitrateKbps)
        assertNull(hevc.trimEndMs) // 0 = fino a fine
        assertEquals(90, hevc.rotate)

        val webm = mapConvertParams("WebM", 854, 480, 30, 2500, 128,
            0, 0, 0, false, 854, 480, null, hasAudio = true)!!
        assertEquals("webm", webm.container)
        assertEquals("vp9", webm.videoCodec)
        assertEquals("opus", webm.audioCodec)
    }

    @Test fun mapAudioOnly() {
        val mp3 = mapConvertParams("MP3", 0, 0, 0, 0, 192,
            1_000, 0, 0, false, 0, 0, null, hasAudio = true)!!
        assertEquals("mp3", mp3.container)
        assertNull(mp3.videoCodec)
        assertEquals("mp3", mp3.audioCodec)
        assertNull(mp3.width); assertNull(mp3.fps)
        assertNull(mp3.videoBitrateKbps)
        assertEquals(192, mp3.audioBitrateKbps)

        val ogg = mapConvertParams("OGG", 0, 0, 0, 0, 160,
            0, 0, 0, false, 0, 0, null, hasAudio = true)!!
        assertEquals("ogg", ogg.container)
        assertEquals("opus", ogg.audioCodec)
    }

    @Test fun mapBlockedFormats() {
        assertNull(mapConvertParams("FLAC", 0, 0, 0, 0, 0,
            0, 0, 0, false, 0, 0, null, hasAudio = true))
        assertNull(mapConvertParams("WAV", 0, 0, 0, 0, 0,
            0, 0, 0, false, 0, 0, null, hasAudio = true))
        assertNotNull(serverBlockReason("FLAC", interpolate = false))
        assertNotNull(serverBlockReason("MP4", interpolate = true))
        assertNull(serverBlockReason("MP4", interpolate = false))
    }

    @Test fun cropCentered() {
        // 16:9 -> 9:16 verticale: crop larghezza centrato, pari.
        val crop = centeredCrop(1920, 1080, 1080, 1920)
        assertEquals("608:1080:656:0", crop)
        // Stesso rapporto: nessun crop.
        assertNull(centeredCrop(1920, 1080, 1280, 720))
        assertNull(centeredCrop(0, 0, 1280, 720))
        val p = mapConvertParams("MP4", 1080, 1920, 30, 8000, 160,
            0, 0, 0, fillCrop = true, 1920, 1080, null, hasAudio = true)!!
        assertEquals("608:1080:656:0", p.crop)
    }

    @Test fun oddDimensionsMadeEven() {
        val p = mapConvertParams("MP4", 1279, 719, 30, 4000, 128,
            0, 0, 0, false, 1279, 719, null, hasAudio = true)!!
        assertEquals(1278, p.width)
        assertEquals(718, p.height)
    }

    // ---------- mapping Editor ----------

    @Test fun editorBlockReasons() {
        assertNull(editorServerBlockReason(1, "VIDEO", 1f, 1f,
            hasText = false, subtitles = false))
        assertTrue(editorServerBlockReason(3, "VIDEO", 1f, 1f,
            false, false)!!.contains("clip singola"))
        assertNotNull(editorServerBlockReason(1, "PHOTO", 1f, 1f,
            false, false))
        assertNotNull(editorServerBlockReason(1, "VIDEO", 2f, 1f,
            false, false))
        assertNotNull(editorServerBlockReason(1, "VIDEO", 1f, 0.5f,
            false, false))
        assertNotNull(editorServerBlockReason(1, "VIDEO", 1f, 1f,
            hasText = true, subtitles = false))
        assertNotNull(editorServerBlockReason(1, "VIDEO", 1f, 1f,
            hasText = false, subtitles = true))
        assertNotNull(editorServerBlockReason(0, "", 1f, 1f,
            false, false))
    }

    @Test fun mapEditorFitsBoxPreservingAspect() {
        // Sorgente 4:3 in box 16:9 1080p: contenuta, niente distorsione.
        val p = mapEditorParams(boxW = 1920, boxH = 1080,
            srcW = 1440, srcH = 1080, fps = 30, videoKbps = 12000,
            audioKbps = 192, trimStartMs = 2_000, trimEndMs = 12_000,
            sourceDurationMs = 60_000)
        assertEquals("mp4", p.container)
        assertEquals("h264", p.videoCodec)
        assertEquals(1440, p.width)
        assertEquals(1080, p.height)
        assertEquals(2_000L, p.trimStartMs)
        assertEquals(12_000L, p.trimEndMs)
        // Taglio fino a fine sorgente = trimEnd null.
        val full = mapEditorParams(1920, 1080, 3840, 2160, 60, 45000,
            192, 0, 60_000, 60_000)
        assertEquals(1920, full.width)
        assertEquals(1080, full.height)
        assertNull(full.trimEndMs)
        // Mai upscale: sorgente piccola resta piccola.
        val small = mapEditorParams(1920, 1080, 640, 360, 30, 8000,
            192, 0, 10_000, 10_000)
        assertEquals(640, small.width)
        assertEquals(360, small.height)
    }

    // ---------- progresso / motore ----------

    @Test fun progressNormalization() {
        assertEquals(0.5f, normalizeServerProgress(0.5))
        assertEquals(0.5f, normalizeServerProgress(50.0))
        assertEquals(1f, normalizeServerProgress(100.0))
        assertEquals(-1f, normalizeServerProgress(-1.0))
    }

    @Test fun nullableServerStringsNeverBecomeNullText() {
        // Regressione karaoke IA 2026-12-31: org.json optString su
        // JSON null restituisce "null" e il job running sembrava fallito.
        assertNull(cleanNullableServerString("null", isJsonNull = true))
        assertNull(cleanNullableServerString("null", isJsonNull = false))
        assertNull(cleanNullableServerString("", isJsonNull = false))
        assertNull(cleanNullableServerString(null, isJsonNull = false))
        assertEquals("errore vero",
            cleanNullableServerString(" errore vero ", isJsonNull = false))
        val running = ServerJobStatus("running", 0.1f, "Separazione",
            null, null, -1, cleanNullableServerString("null", true))
        assertTrue(!running.failed)
    }

    @Test fun engineLabels() {
        assertTrue(engineLabel("h264_nvenc", null).contains("NVENC"))
        assertTrue(engineLabel("libx264", null).contains("CPU"))
        assertTrue(engineLabel(null, true).contains("NVENC"))
        assertTrue(engineLabel(null, false).contains("CPU"))
        assertTrue(engineLabel("", null).contains("non dichiarato"))
    }
}
