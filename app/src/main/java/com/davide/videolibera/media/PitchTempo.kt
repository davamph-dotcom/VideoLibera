package com.davide.videolibera.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Motore originale suite Davide: cambio tonalità (±12 semitoni, durata
 * invariata) e tempo (velocità senza cambio pitch), tutto locale/offline.
 *
 * Catena: WSOLA (time-stretch con ricerca di similarità, finestra Hann,
 * overlap-add normalizzato) + resample sinc finestrato Blackman con
 * anti-alias. Per r = 2^(semitoni/12) e tempo t: stretch WSOLA s = r/t,
 * poi resample passo r => pitch x r, durata / t. Nessuna libreria esterna
 * (niente SoundTouch/LGPL): codice originale.
 *
 * Artefatti dichiarati: WSOLA può dare leggera "grana"/riverbero metallico
 * su transitori e polifonia densa, più evidente oltre ±7 semitoni o tempo
 * estremo; il formante vocale si sposta con il pitch (effetto chipmunk
 * oltre +5/+7 sulla voce). Latenza streaming dichiarata da [latencyMs].
 */
object PitchTempo {
    const val MIN_SEMITONES = -12
    const val MAX_SEMITONES = 12
    const val MIN_TEMPO_PERCENT = 50
    const val MAX_TEMPO_PERCENT = 150

    fun ratio(semitones: Int): Double = 2.0.pow(semitones.coerceIn(-12, 12) / 12.0)

    fun windowFrames(sampleRate: Int): Int = if (sampleRate >= 32000) 2048 else 1024

    /** Latenza algoritmica streaming (finestra + ricerca + sinc), ms. */
    fun latencyMs(sampleRate: Int): Int {
        val w = windowFrames(sampleRate)
        return ((w + w / 4 + 64) * 1000.0 / sampleRate).roundToInt()
    }

    /**
     * Offline: processa tutto il buffer interleaved. Lunghezza in uscita
     * esatta round(frameIngresso / tempo). semitoni=0 e tempo=1 => copia.
     */
    fun processInterleaved(
        input: FloatArray, channels: Int, sampleRate: Int,
        semitones: Int, tempoFactor: Double,
        onProgress: ((Float) -> Unit)? = null,
    ): FloatArray {
        require(channels in 1..2) { "canali non supportati: $channels" }
        require(sampleRate > 0) { "sample rate non valido" }
        val st = semitones.coerceIn(MIN_SEMITONES, MAX_SEMITONES)
        val tempo = tempoFactor.coerceIn(0.5, 1.5)
        val inFrames = input.size / channels
        if (inFrames == 0) return FloatArray(0)
        if (st == 0 && tempo == 1.0) return input.copyOf()
        val expected = max(1, (inFrames / tempo).roundToInt())
        val stream = PitchTempoStream(channels, sampleRate, st, tempo)
        val out = FloatArray(expected * channels)
        var outFrames = 0
        val chunk = 16384
        var fed = 0
        val pullBuf = FloatArray(chunk * channels)
        while (fed < inFrames) {
            val n = min(chunk, inFrames - fed)
            stream.feed(input, fed * channels, n)
            fed += n
            while (true) {
                val got = stream.pull(pullBuf, chunk)
                if (got == 0) break
                val take = min(got, expected - outFrames)
                if (take > 0) {
                    System.arraycopy(pullBuf, 0, out, outFrames * channels,
                        take * channels)
                    outFrames += take
                }
                if (got < chunk) break
            }
            onProgress?.invoke(fed.toFloat() / inFrames)
        }
        stream.flush()
        while (outFrames < expected) {
            val got = stream.pull(pullBuf, min(chunk, expected - outFrames))
            if (got == 0) break // resto resta silenzio (non deve succedere)
            System.arraycopy(pullBuf, 0, out, outFrames * channels, got * channels)
            outFrames += got
        }
        onProgress?.invoke(1f)
        return out
    }
}

/** Coda float interleaved con indici assoluti in frame. */
private class FrameQueue(private val channels: Int) {
    var buf = FloatArray(8192 * channels)
    var mono = FloatArray(8192)
    var startFrame = 0L   // indice assoluto del frame buf[0]
    var frames = 0        // frame validi in buf
    val endFrame: Long get() = startFrame + frames

    fun append(src: FloatArray, srcOffset: Int, count: Int) {
        ensure(frames + count)
        System.arraycopy(src, srcOffset, buf, frames * channels, count * channels)
        for (f in 0 until count) {
            var s = 0f
            val base = (frames + f) * channels
            for (c in 0 until channels) s += buf[base + c]
            mono[frames + f] = s / channels
        }
        frames += count
    }

    fun appendZeros(count: Int) {
        ensure(frames + count)
        java.util.Arrays.fill(buf, frames * channels, (frames + count) * channels, 0f)
        java.util.Arrays.fill(mono, frames, frames + count, 0f)
        frames += count
    }

    /** Scarta i frame con indice assoluto < [absFrame]. */
    fun dropBefore(absFrame: Long) {
        val drop = min(frames.toLong(), max(0L, absFrame - startFrame)).toInt()
        if (drop <= 0) return
        System.arraycopy(buf, drop * channels, buf, 0, (frames - drop) * channels)
        System.arraycopy(mono, drop, mono, 0, frames - drop)
        frames -= drop
        startFrame += drop
    }

    fun sample(absFrame: Long, ch: Int): Float {
        val i = (absFrame - startFrame).toInt()
        return if (i in 0 until frames) buf[i * channels + ch] else 0f
    }

    fun monoAt(absFrame: Long): Float {
        val i = (absFrame - startFrame).toInt()
        return if (i in 0 until frames) mono[i] else 0f
    }

    private fun ensure(capFrames: Int) {
        if (capFrames * channels <= buf.size) return
        var newCap = buf.size / channels
        while (newCap < capFrames) newCap *= 2
        buf = buf.copyOf(newCap * channels)
        mono = mono.copyOf(newCap)
    }
}

/**
 * Streaming pitch/tempo: feed() frame in ingresso, pull() frame pronti.
 * Stesso motore dell'offline. flush() a fine flusso per drenare la coda.
 */
class PitchTempoStream(
    private val channels: Int,
    private val sampleRate: Int,
    semitones: Int,
    tempoFactor: Double,
) {
    private val r = PitchTempo.ratio(semitones)
    private val tempo = tempoFactor.coerceIn(0.5, 1.5)
    private val stretch = r / tempo          // fattore WSOLA
    private val wsolaActive = abs(stretch - 1.0) > 0.001
    private val resampleActive = abs(r - 1.0) > 0.0001

    // --- Stadio WSOLA ---
    private val win = PitchTempo.windowFrames(sampleRate)
    private val hop = win / 4
    private val overlap = win - hop
    private val tol = win / 4
    private val hann = FloatArray(win) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (win - 1))).toFloat()
    }
    private val inQ = FrameQueue(channels)
    // Accumulatore OLA (uscita WSOLA, prima del resample)
    private var ola = FloatArray(8192 * channels)
    private var olaWin = FloatArray(8192)
    private var olaStart = 0L      // frame assoluto di ola[0]
    private var olaFrames = 0      // frame allocati/validi nell'accumulatore
    private var synthPos = 0L      // prossimo frame di sintesi
    private var anaPos = 0.0       // posizione nominale di analisi (ingresso)
    private var grainsDone = 0L

    // --- Stadio resample sinc ---
    private val midQ = FrameQueue(channels)   // uscita WSOLA finalizzata
    private var midPulled = 0L                // frame già passati al resample
    private var outIndex = 0L                 // prossimo frame di uscita
    private val cutoff = min(1.0, 0.95 / r)
    private val sincHalf = (16.0 / cutoff).ceilToInt()

    private var flushed = false
    private var maxOutputFrames = Long.MAX_VALUE
    var inputFramesFed = 0L; private set
    var outputFramesPulled = 0L; private set

    fun feed(input: FloatArray, offset: Int, frames: Int) {
        check(!flushed) { "feed dopo flush" }
        if (frames <= 0) return
        inputFramesFed += frames
        if (wsolaActive) {
            inQ.append(input, offset, frames)
            runWsola()
        } else {
            midQ.append(input, offset, frames)
        }
    }

    fun flush() {
        if (flushed) return
        flushed = true
        if (wsolaActive) {
            // Zeri di coda: permettono agli ultimi grani di completarsi.
            inQ.appendZeros(win + tol + hop * 2)
            runWsola()
            finalizeOla(forceAll = true)
        }
        if (resampleActive) midQ.appendZeros(sincHalf + 4)
        maxOutputFrames = (inputFramesFed / tempo).roundToInt().toLong() + 2
    }

    /** Copia fino a [maxFrames] frame pronti in [out]; ritorna quanti. */
    fun pull(out: FloatArray, maxFrames: Int): Int {
        if (maxFrames <= 0) return 0
        if (!resampleActive) {
            val avail = midQ.frames
            val n = min(maxFrames, avail)
            if (n > 0) {
                System.arraycopy(midQ.buf, 0, out, 0, n * channels)
                midQ.dropBefore(midQ.startFrame + n)
                outputFramesPulled += n
            }
            return n
        }
        var produced = 0
        while (produced < maxFrames) {
            if (outIndex >= maxOutputFrames) break
            val center = outIndex * r
            // Serve ingresso fino a center + sincHalf.
            val needUntil = floor(center).toLong() + sincHalf
            if (needUntil >= midQ.endFrame && !flushed) break
            for (c in 0 until channels) {
                var acc = 0.0
                val f0 = ceil(center - sincHalf).toLong()
                val f1 = floor(center + sincHalf).toLong()
                var f = f0
                while (f <= f1) {
                    val d = (f - center) * cutoff
                    val sinc = if (abs(d) < 1e-9) 1.0 else sin(PI * d) / (PI * d)
                    val x = (f - center) / sincHalf
                    val black = if (abs(x) >= 1.0) 0.0 else
                        0.42 + 0.5 * cos(PI * x) + 0.08 * cos(2.0 * PI * x)
                    acc += midQ.sample(f, c) * sinc * black
                    f++
                }
                out[produced * channels + c] = (acc * cutoff).toFloat()
            }
            outIndex++
            produced++
            // Libera ingresso non più necessario.
            if (produced % 512 == 0)
                midQ.dropBefore(floor(outIndex * r).toLong() - sincHalf - 2)
        }
        midQ.dropBefore(floor(outIndex * r).toLong() - sincHalf - 2)
        outputFramesPulled += produced
        return produced
    }

    private fun runWsola() {
        while (true) {
            val nominal = anaPos.roundToInt().toLong()
            // Per decidere il grano servono ingresso fino a nominal+tol+win.
            if (nominal + tol + win > inQ.endFrame) break
            if (flushed && nominal >= inputFramesFed) break
            nominalHint = nominal
            val delta = if (grainsDone == 0L) 0 else searchDelta(nominal)
            addGrain(nominal + delta)
            synthPos += hop
            anaPos += hop / stretch
            grainsDone++
            finalizeOla(forceAll = false)
            inQ.dropBefore(nominal - tol - hop)
        }
    }

    /** Delta che massimizza la correlazione col tail già sintetizzato. */
    private fun searchDelta(nominal: Long): Int {
        // Riferimento mono normalizzato, calcolato una volta per grano.
        val refStart = (synthPos - olaStart).toInt()
        if (refStart < 0 || refStart + overlap > olaFrames) return 0
        val ref = FloatArray(overlap)
        for (i in 0 until overlap) {
            val w = olaWin[refStart + i]
            if (w > 1e-4f) {
                var sum = 0f
                val base = (refStart + i) * channels
                for (c in 0 until channels) sum += ola[base + c]
                ref[i] = sum / channels / w
            }
        }
        var bestDelta = 0
        var bestScore = Double.NEGATIVE_INFINITY
        // Ricerca grossa passo 2 su campioni decimati x4, poi raffina ±2.
        var d = -tol
        while (d <= tol) {
            val score = corr(nominal + d, ref, step = 4)
            if (score > bestScore) { bestScore = score; bestDelta = d }
            d += 2
        }
        val lo = max(-tol, bestDelta - 2)
        val hi = min(tol, bestDelta + 2)
        for (dd in lo..hi) {
            val score = corr(nominal + dd, ref, step = 1)
            if (score > bestScore) { bestScore = score; bestDelta = dd }
        }
        return bestDelta
    }

    private var nominalHint = 0L
    private fun corr(candStart: Long, ref: FloatArray, step: Int): Double {
        var num = 0.0; var denA = 0.0; var denB = 0.0
        val baseIdx = (candStart - inQ.startFrame).toInt()
        val mono = inQ.mono
        var i = 0
        while (i < overlap) {
            val r = ref[i]
            val idx = baseIdx + i
            val cand = if (idx in 0 until inQ.frames) mono[idx] else 0f
            num += r * cand
            denA += r * r
            denB += cand * cand
            i += step
        }
        val den = kotlin.math.sqrt(denA * denB)
        if (den < 1e-12) return 0.0
        // Penalità anti-eco: la correlazione normalizzata da sola può
        // ricopiare grani passati simili; premia grano nominale e
        // ampiezza simile al riferimento.
        val dist = abs(candStart - nominalHint).toDouble() / max(1, tol)
        val ampRatio = kotlin.math.sqrt(denB / max(denA, 1e-12))
        val ampPen = abs(kotlin.math.ln(max(ampRatio, 1e-6))) * 0.35
        return num / den - dist * 0.45 - ampPen
    }

    private fun addGrain(srcStart: Long) {
        val dstStart = (synthPos - olaStart).toInt()
        ensureOla(dstStart + win)
        if (dstStart + win > olaFrames) {
            // Azzera la zona nuova: dopo la compattazione lì restano
            // campioni vecchi che altrimenti rientrano come eco/rimbombo
            // (bug trovato da Davide in KaraokeLibera, harness: coda
            // 0,48 dopo fine segnale -> 0,0 con questa correzione).
            java.util.Arrays.fill(ola, olaFrames * channels,
                (dstStart + win) * channels, 0f)
            java.util.Arrays.fill(olaWin, olaFrames, dstStart + win, 0f)
            olaFrames = dstStart + win
        }
        for (i in 0 until win) {
            val w = hann[i]
            val srcFrame = srcStart + i
            val dstBase = (dstStart + i) * channels
            for (c in 0 until channels)
                ola[dstBase + c] += inQ.sample(srcFrame, c) * w
            olaWin[dstStart + i] += w
        }
    }

    /** Sposta i frame OLA finalizzati (prima di synthPos) in midQ. */
    private fun finalizeOla(forceAll: Boolean) {
        val readyUntil = if (forceAll) olaStart + olaFrames else synthPos
        val count = (readyUntil - midPulled).toInt()
        if (count <= 0) return
        val tmp = FloatArray(count * channels)
        for (f in 0 until count) {
            val idx = (midPulled + f - olaStart).toInt()
            val w = if (idx in 0 until olaFrames) olaWin[idx] else 0f
            val gain = when {
                w >= 0.05f -> 1f / w
                w > 0f -> (w / 0.05f) / 0.05f  // fade morbido ai bordi
                else -> 0f
            }
            for (c in 0 until channels)
                tmp[f * channels + c] =
                    if (idx in 0 until olaFrames) ola[idx * channels + c] * gain else 0f
        }
        midQ.append(tmp, 0, count)
        midPulled += count
        // Compatta l'accumulatore: scarta prima di synthPos-overlap.
        val keepFrom = max(olaStart, synthPos - overlap)
        val drop = (keepFrom - olaStart).toInt()
        if (drop > 8192) {
            System.arraycopy(ola, drop * channels, ola, 0,
                (olaFrames - drop) * channels)
            System.arraycopy(olaWin, drop, olaWin, 0, olaFrames - drop)
            olaFrames -= drop
            olaStart = keepFrom
        }
    }

    private fun ensureOla(capFrames: Int) {
        if (capFrames * channels <= ola.size) return
        var newCap = ola.size / channels
        while (newCap < capFrames) newCap *= 2
        ola = ola.copyOf(newCap * channels)
        olaWin = olaWin.copyOf(newCap)
    }
}

private fun Double.ceilToInt(): Int = ceil(this).toInt()
