package com.davide.videolibera.media

import java.io.File
import java.io.RandomAccessFile

/**
 * Faststart MP4 originale: sposta il box `moov` prima di `mdat`
 * (MediaMuxer lo scrive in fondo) correggendo gli offset assoluti
 * in stco/co64. Così TV Box e player in streaming partono subito
 * senza leggere tutto il file. Ritorna true se ha spostato o se
 * moov era già davanti; false se struttura non riconosciuta
 * (il file resta com'era, mai corrotto).
 */
fun mp4Faststart(file: File): Boolean {
    return runCatching {
        val data = file.readBytes()
        if (data.size < 16) return false
        data class Box(val type: String, val start: Int, val size: Long)
        fun u32(off: Int): Long =
            ((data[off].toLong() and 0xFF) shl 24) or
            ((data[off + 1].toLong() and 0xFF) shl 16) or
            ((data[off + 2].toLong() and 0xFF) shl 8) or
            (data[off + 3].toLong() and 0xFF)
        fun u64(off: Int): Long = (u32(off) shl 32) or u32(off + 4)
        val boxes = ArrayList<Box>()
        var pos = 0
        while (pos + 8 <= data.size) {
            var size = u32(pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            var header = 8
            if (size == 1L) { // largesize 64 bit
                if (pos + 16 > data.size) return false
                size = u64(pos + 8); header = 16
            } else if (size == 0L) {
                size = (data.size - pos).toLong()
            }
            if (size < header || pos + size > data.size) return false
            boxes.add(Box(type, pos, size))
            pos += size.toInt()
        }
        if (pos != data.size) return false
        val moov = boxes.firstOrNull { it.type == "moov" } ?: return false
        val mdat = boxes.firstOrNull { it.type == "mdat" } ?: return false
        if (moov.start < mdat.start) return true // già faststart

        // Nuovo ordine: tutto ciò che precede mdat (ftyp/free/...),
        // poi moov, poi il resto nell'ordine originale.
        val before = boxes.filter { it.start < mdat.start }
        val rest = boxes.filter { it.start >= mdat.start && it !== moov }
        val shift = moov.size // mdat e seguenti slittano di moov.size,
        // ma moov si sposta indietro: gli offset chunk puntano dentro
        // mdat, quindi vanno aumentati di moov.size solo se il chunk
        // era dopo l'inizio di mdat (sempre vero per file muxer).
        val moovBytes = data.copyOfRange(moov.start,
            moov.start + moov.size.toInt())
        // Correggi stco/co64 dentro la copia di moov.
        fun patch(container: ByteArray, from: Int, to: Int): Boolean {
            var p = from
            while (p + 8 <= to) {
                var sz = ((container[p].toLong() and 0xFF) shl 24) or
                    ((container[p + 1].toLong() and 0xFF) shl 16) or
                    ((container[p + 2].toLong() and 0xFF) shl 8) or
                    (container[p + 3].toLong() and 0xFF)
                val type = String(container, p + 4, 4, Charsets.US_ASCII)
                var hdr = 8
                if (sz == 1L) {
                    if (p + 16 > to) return false
                    sz = (((container[p + 8].toLong() and 0xFF) shl 56) or
                        ((container[p + 9].toLong() and 0xFF) shl 48) or
                        ((container[p + 10].toLong() and 0xFF) shl 40) or
                        ((container[p + 11].toLong() and 0xFF) shl 32) or
                        ((container[p + 12].toLong() and 0xFF) shl 24) or
                        ((container[p + 13].toLong() and 0xFF) shl 16) or
                        ((container[p + 14].toLong() and 0xFF) shl 8) or
                        (container[p + 15].toLong() and 0xFF))
                    hdr = 16
                } else if (sz == 0L) sz = (to - p).toLong()
                if (sz < hdr || p + sz > to) return false
                val end = p + sz.toInt()
                when (type) {
                    "stco" -> {
                        if (p + hdr + 8 > end) return false
                        val count = ((container[p + hdr + 4].toInt() and 0xFF) shl 24) or
                            ((container[p + hdr + 5].toInt() and 0xFF) shl 16) or
                            ((container[p + hdr + 6].toInt() and 0xFF) shl 8) or
                            (container[p + hdr + 7].toInt() and 0xFF)
                        var e = p + hdr + 8
                        repeat(count) {
                            if (e + 4 > end) return false
                            val v = ((container[e].toLong() and 0xFF) shl 24) or
                                ((container[e + 1].toLong() and 0xFF) shl 16) or
                                ((container[e + 2].toLong() and 0xFF) shl 8) or
                                (container[e + 3].toLong() and 0xFF)
                            val nv = v + shift
                            if (nv > 0xFFFFFFFFL) return false
                            container[e] = (nv shr 24).toByte()
                            container[e + 1] = (nv shr 16).toByte()
                            container[e + 2] = (nv shr 8).toByte()
                            container[e + 3] = nv.toByte()
                            e += 4
                        }
                    }
                    "co64" -> {
                        if (p + hdr + 8 > end) return false
                        val count = ((container[p + hdr + 4].toInt() and 0xFF) shl 24) or
                            ((container[p + hdr + 5].toInt() and 0xFF) shl 16) or
                            ((container[p + hdr + 6].toInt() and 0xFF) shl 8) or
                            (container[p + hdr + 7].toInt() and 0xFF)
                        var e = p + hdr + 8
                        repeat(count) {
                            if (e + 8 > end) return false
                            var v = 0L
                            for (k in 0 until 8)
                                v = (v shl 8) or (container[e + k].toLong() and 0xFF)
                            val nv = v + shift
                            for (k in 7 downTo 0) {
                                container[e + k] = (nv shr (8 * (7 - k))).toByte()
                            }
                            e += 8
                        }
                    }
                    "moov", "trak", "mdia", "minf", "stbl", "edts", "dinf" ->
                        if (!patch(container, p + hdr, end)) return false
                }
                p = end
            }
            return p == to
        }
        if (!patch(moovBytes, 0, moovBytes.size)) return false

        val tmp = File(file.parentFile, file.name + ".faststart")
        tmp.outputStream().buffered().use { out ->
            for (b in before) out.write(data, b.start, b.size.toInt())
            out.write(moovBytes)
            for (b in rest) out.write(data, b.start, b.size.toInt())
        }
        if (tmp.length() != data.size.toLong()) { tmp.delete(); return false }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true); tmp.delete()
        }
        true
    }.getOrDefault(false)
}
