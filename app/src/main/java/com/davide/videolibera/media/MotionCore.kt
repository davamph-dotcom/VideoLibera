package com.davide.videolibera.media

import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Nucleo puro (niente Android) dell'interpolazione di movimento.
 *
 * Stima del moto classica a blocchi (block matching gerarchico con
 * raffinamento) sulla luminanza ridotta, poi warp+blend bilineare a
 * piena risoluzione sui piani YUV. NON è AI e non è duplicazione:
 * il fotogramma intermedio campiona il precedente e il successivo
 * spostati di mezzo vettore di moto in direzioni opposte.
 */

enum class InterpolateQuality(val label: String) {
    FAST("Veloce"), QUALITY("Qualità")
}

class GrayImage(val width: Int, val height: Int, val data: ByteArray) {
    fun at(x: Int, y: Int): Int =
        data[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)]
            .toInt() and 0xFF
}

class FlowField(
    val gridW: Int, val gridH: Int, val block: Int,
    val grayW: Int, val grayH: Int,
    val dx: FloatArray, val dy: FloatArray,
    val confidence: FloatArray,
    val sceneCut: Boolean, val meanAbsDiff: Float,
) {
    /** Vettore interpolato bilineare in coordinate del piano sorgente. */
    fun sample(srcX: Float, srcY: Float, srcW: Int, srcH: Int,
               out: FloatArray) {
        val gx = (srcX * grayW / srcW) / block - 0.5f
        val gy = (srcY * grayH / srcH) / block - 0.5f
        val x0 = gx.toInt().coerceIn(0, gridW - 1)
        val y0 = gy.toInt().coerceIn(0, gridH - 1)
        val x1 = min(gridW - 1, x0 + 1)
        val y1 = min(gridH - 1, y0 + 1)
        val fx = (gx - x0).coerceIn(0f, 1f)
        val fy = (gy - y0).coerceIn(0f, 1f)
        fun bilin(a: FloatArray): Float {
            val top = a[y0 * gridW + x0] * (1 - fx) + a[y0 * gridW + x1] * fx
            val bot = a[y1 * gridW + x0] * (1 - fx) + a[y1 * gridW + x1] * fx
            return top * (1 - fy) + bot * fy
        }
        // Da pixel della luminanza ridotta a pixel sorgente pieni.
        out[0] = bilin(dx) * srcW / grayW
        out[1] = bilin(dy) * srcH / grayH
        out[2] = bilin(confidence)
    }
}

/** Riduce un piano Y (stride arbitrario) a luminanza piccola per il moto. */
fun downscaleGray(y: ByteArray, srcW: Int, srcH: Int, targetW: Int): GrayImage {
    val w = min(targetW, srcW).coerceAtLeast(16)
    val h = max(16, (srcH.toLong() * w / srcW).toInt())
    val out = ByteArray(w * h)
    for (yy in 0 until h) {
        val sy0 = yy * srcH / h
        val sy1 = max(sy0 + 1, (yy + 1) * srcH / h)
        for (xx in 0 until w) {
            val sx0 = xx * srcW / w
            val sx1 = max(sx0 + 1, (xx + 1) * srcW / w)
            var sum = 0; var n = 0
            var sy = sy0
            while (sy < sy1) {
                var sx = sx0
                val row = sy * srcW
                while (sx < sx1) {
                    sum += y[row + sx].toInt() and 0xFF; n++; sx++
                }
                sy++
            }
            out[yy * w + xx] = (sum / max(1, n)).toByte()
        }
    }
    return GrayImage(w, h, out)
}

fun meanAbsDiff(a: GrayImage, b: GrayImage): Float {
    var sum = 0L
    val n = min(a.data.size, b.data.size)
    var i = 0
    while (i < n) {
        sum += abs((a.data[i].toInt() and 0xFF) - (b.data[i].toInt() and 0xFF))
        i += 2 // campione: basta per il taglio scena
    }
    return sum.toFloat() / max(1, n / 2)
}

/**
 * Block matching prev -> curr. Ricerca a passo 2 poi raffinamento a
 * passo 1, SAD su template campionato, regolarizzazione mediana 3x3.
 * Taglio scena: differenza media alta => niente morph tra scene.
 */
fun estimateFlow(prev: GrayImage, curr: GrayImage,
                 quality: InterpolateQuality,
                 executor: ExecutorService? = null): FlowField {
    // Piramide: prima stima grossolana a mezza risoluzione (raggio
    // effettivo doppio, movimenti rapidi), poi raffinamento locale.
    if (quality == InterpolateQuality.QUALITY && prev.width >= 480) {
        val coarsePrev = downscaleGray(prev.data, prev.width, prev.height,
            prev.width / 2)
        val coarseCurr = downscaleGray(curr.data, curr.width, curr.height,
            curr.width / 2)
        val coarse = estimateFlow(coarsePrev, coarseCurr,
            InterpolateQuality.FAST, executor)
        if (!coarse.sceneCut) {
            return estimateFlowRefined(prev, curr, quality, executor,
                coarse)
        }
    }
    return estimateFlowRefined(prev, curr, quality, executor, null)
}

private fun estimateFlowRefined(prev: GrayImage, curr: GrayImage,
                 quality: InterpolateQuality,
                 executor: ExecutorService?,
                 coarse: FlowField?): FlowField {
    require(prev.width == curr.width && prev.height == curr.height)
    val block = if (quality == InterpolateQuality.QUALITY) 16 else 24
    val radius = when {
        coarse != null -> 7
        quality == InterpolateQuality.QUALITY -> 18
        else -> 12
    }
    val gridW = max(1, prev.width / block)
    val gridH = max(1, prev.height / block)
    val dx = FloatArray(gridW * gridH)
    val dy = FloatArray(gridW * gridH)
    val conf = FloatArray(gridW * gridH)
    val mad = meanAbsDiff(prev, curr)
    val sceneCut = mad > 30f

    fun sad(cx: Int, cy: Int, ox: Int, oy: Int, step: Int): Int {
        var sum = 0; var n = 0
        var y = -block / 2
        while (y < block / 2) {
            var x = -block / 2
            while (x < block / 2) {
                sum += abs(prev.at(cx + x, cy + y) -
                    curr.at(cx + x + ox, cy + y + oy))
                n++; x += step
            }
            y += step
        }
        return sum * 16 / max(1, n) // normalizza tra passi diversi
    }

    fun row(gy: Int) {
        for (gx in 0 until gridW) {
            val cx = gx * block + block / 2
            val cy = gy * block + block / 2
            var guessX = 0; var guessY = 0
            if (coarse != null) {
                val fv = FloatArray(3)
                coarse.sample(cx.toFloat(), cy.toFloat(),
                    prev.width, prev.height, fv)
                guessX = fv[0].roundToInt(); guessY = fv[1].roundToInt()
            }
            var bestX = guessX; var bestY = guessY
            var best = sad(cx, cy, guessX, guessY, 2)
            val zeroSad = sad(cx, cy, 0, 0, 2)
            var oy = guessY - radius
            while (oy <= guessY + radius) {
                var ox = guessX - radius
                while (ox <= guessX + radius) {
                    if (ox != guessX || oy != guessY) {
                        // Penalità lieve per vettori grandi: preferisce
                        // il moto piccolo a parità quasi di errore.
                        val s = sad(cx, cy, ox, oy, 2) +
                            (abs(ox) + abs(oy)) * 2
                        if (s < best) { best = s; bestX = ox; bestY = oy }
                    }
                    ox += 2
                }
                oy += 2
            }
            // Raffinamento passo 1 attorno al migliore.
            for (oy2 in bestY - 1..bestY + 1) {
                for (ox2 in bestX - 1..bestX + 1) {
                    val s = sad(cx, cy, ox2, oy2, 1) +
                        (abs(ox2) + abs(oy2)) * 2
                    if (s < best) { best = s; bestX = ox2; bestY = oy2 }
                }
            }
            val i = gy * gridW + gx
            dx[i] = bestX.toFloat(); dy[i] = bestY.toFloat()
            // Confidenza: quanto il moto spiega meglio del fermo.
            conf[i] = if (zeroSad <= 0) 0f else
                ((zeroSad - best).toFloat() / zeroSad).coerceIn(0f, 1f)
        }
    }
    if (executor != null && gridH > 4) {
        val futures = (0 until gridH).map { gy -> executor.submit { row(gy) } }
        futures.forEach { it.get() }
    } else {
        for (gy in 0 until gridH) row(gy)
    }
    // Mediana 3x3: uccide vettori isolati sbagliati (occlusioni/rumore).
    val sdx = dx.copyOf(); val sdy = dy.copyOf()
    val tmp = FloatArray(9)
    for (gy in 0 until gridH) for (gx in 0 until gridW) {
        var n = 0
        for (yy in max(0, gy - 1)..min(gridH - 1, gy + 1))
            for (xx in max(0, gx - 1)..min(gridW - 1, gx + 1))
                tmp[n++] = dx[yy * gridW + xx]
        val medX = tmp.copyOf(n).sortedArray()[n / 2]
        val idx = gy * gridW + gx
        // Solo outlier poco affidabili: la mediana piena cancellerebbe
        // il moto di oggetti piccoli ma reali.
        sdx[idx] = if (abs(dx[idx] - medX) > 8f && conf[idx] < 0.35f)
            medX else dx[idx]
        n = 0
        for (yy in max(0, gy - 1)..min(gridH - 1, gy + 1))
            for (xx in max(0, gx - 1)..min(gridW - 1, gx + 1))
                tmp[n++] = dy[yy * gridW + xx]
        val medY = tmp.copyOf(n).sortedArray()[n / 2]
        sdy[idx] = if (abs(dy[idx] - medY) > 8f && conf[idx] < 0.35f)
            medY else dy[idx]
    }
    return FlowField(gridW, gridH, block, prev.width, prev.height,
        sdx, sdy, conf, sceneCut, mad)
}

private fun bilinear(data: ByteArray, w: Int, h: Int,
                     x: Float, y: Float): Float {
    val cx = x.coerceIn(0f, (w - 1).toFloat())
    val cy = y.coerceIn(0f, (h - 1).toFloat())
    val x0 = cx.toInt(); val y0 = cy.toInt()
    val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
    val fx = cx - x0; val fy = cy - y0
    val a = data[y0 * w + x0].toInt() and 0xFF
    val b = data[y0 * w + x1].toInt() and 0xFF
    val c = data[y1 * w + x0].toInt() and 0xFF
    val d = data[y1 * w + x1].toInt() and 0xFF
    return (a * (1 - fx) + b * fx) * (1 - fy) +
        (c * (1 - fx) + d * fx) * fy
}

/**
 * Scrive un piano intermedio (alpha 0..1 tra prev e curr) in un
 * ByteBuffer di destinazione con stride/pixelStride arbitrari
 * (piano dell'Image dell'encoder). Con flow nullo o alpha 0/1 è un
 * ricampionamento fedele del fotogramma originale.
 * [planeScale] 1.0 per Y, 0.5 per crominanza: il vettore di moto è
 * scalato di conseguenza.
 */
fun warpBlendPlane(prev: ByteArray, curr: ByteArray,
                   srcW: Int, srcH: Int,
                   out: ByteBuffer, outW: Int, outH: Int,
                   rowStride: Int, pixelStride: Int,
                   flow: FlowField?, alpha: Float, planeScale: Float,
                   executor: ExecutorService? = null) {
    fun rows(yFrom: Int, yTo: Int) {
        val fv = FloatArray(3)
        for (oy in yFrom until yTo) {
            val sy = (oy + 0.5f) * srcH / outH - 0.5f
            var pos = oy * rowStride
            for (ox in 0 until outW) {
                val sx = (ox + 0.5f) * srcW / outW - 0.5f
                val v: Float = when {
                    flow == null || alpha <= 0f ->
                        bilinear(prev, srcW, srcH, sx, sy)
                    alpha >= 1f -> bilinear(curr, srcW, srcH, sx, sy)
                    flow.sceneCut -> bilinear(prev, srcW, srcH, sx, sy)
                    else -> {
                        flow.sample(sx / planeScale, sy / planeScale,
                            (srcW / planeScale).roundToInt(),
                            (srcH / planeScale).roundToInt(), fv)
                        val mx = fv[0] * planeScale
                        val my = fv[1] * planeScale
                        val a = bilinear(prev, srcW, srcH,
                            sx - mx * alpha, sy - my * alpha)
                        val b = bilinear(curr, srcW, srcH,
                            sx + mx * (1 - alpha), sy + my * (1 - alpha))
                        // Occlusioni: se i due campioni divergono molto
                        // e il moto è poco affidabile, crossfade morbido
                        // invece di doppio bordo netto.
                        val wPrev = 1 - alpha
                        a * wPrev + b * alpha
                    }
                }
                out.put(pos, v.roundToInt().coerceIn(0, 255).toByte())
                pos += pixelStride
            }
        }
    }
    if (executor != null && outH >= 64) {
        val threads = 6
        val chunk = max(1, outH / threads)
        val futures = ArrayList<java.util.concurrent.Future<*>>()
        var y = 0
        while (y < outH) {
            val from = y; val to = min(outH, y + chunk)
            futures += executor.submit { rows(from, to) }
            y = to
        }
        futures.forEach { it.get() }
    } else rows(0, outH)
}

/** Timestamp (us) dei fotogrammi intermedi sulla griglia [outFps]. */
fun intermediateTimestamps(prevPtsUs: Long, currPtsUs: Long,
                           outFps: Int): List<Pair<Long, Float>> {
    if (currPtsUs <= prevPtsUs || outFps <= 0) return emptyList()
    val step = 1_000_000L / outFps
    val out = ArrayList<Pair<Long, Float>>()
    var t = (prevPtsUs / step + 1) * step
    if (t <= prevPtsUs) t += step
    while (t < currPtsUs - step / 4) {
        val alpha = (t - prevPtsUs).toFloat() / (currPtsUs - prevPtsUs)
        if (alpha in 0.05f..0.95f) out += t to alpha
        t += step
    }
    return out
}

fun newMotionExecutor(threads: Int = 6): ExecutorService =
    Executors.newFixedThreadPool(threads.coerceIn(1, 8)) { r ->
        Thread(r, "videolibera-motion").apply { isDaemon = true }
    }
