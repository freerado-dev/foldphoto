package sk.fold.photo.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Odšumenie pomocou stacionárnej vlnkovej transformácie (à trous, B3 spline)
 * s mäkkým prahovaním. Úroveň šumu sa odhadne automaticky (MAD).
 */
object Denoise {
    private val NSTD = floatArrayOf(0.890f, 0.201f, 0.086f, 0.042f, 0.021f, 0.010f)
    private val K = floatArrayOf(1f / 16, 4f / 16, 6f / 16, 4f / 16, 1f / 16)

    private fun cl(i: Int, n: Int) = if (i < 0) min(-i, n - 1) else if (i >= n) max(2 * n - i - 2, 0) else i

    /** Robustný odhad smerodajnej odchýlky šumu. */
    fun estimateSigma(p: FloatArray, w: Int, h: Int): Float {
        val stepS = max(2, kotlin.math.sqrt(w.toDouble() * h / 250_000).toInt())
        val vals = ArrayList<Float>()
        var y = 2
        while (y < h - 2) {
            var x = 2
            while (x < w - 2) {
                var s = 0f
                for (j in -2..2) { val o = (y + j) * w; for (i in -2..2) s += K[j + 2] * K[i + 2] * p[o + x + i] }
                vals.add(abs(p[y * w + x] - s))
                x += stepS
            }
            y += stepS
        }
        if (vals.isEmpty()) return 1f
        vals.sort()
        return max(0.3f, vals[vals.size / 2] / 0.6745f / NSTD[0])
    }

    private fun convH(src: FloatArray, dst: FloatArray, w: Int, h: Int, s: Int) {
        par(h) { y0, y1 ->
            for (y in y0 until y1) {
                val o = y * w
                for (x in 0 until w) {
                    dst[o + x] = K[0] * src[o + cl(x - 2 * s, w)] + K[1] * src[o + cl(x - s, w)] +
                        K[2] * src[o + x] + K[3] * src[o + cl(x + s, w)] + K[4] * src[o + cl(x + 2 * s, w)]
                }
            }
        }
    }

    private fun convV(src: FloatArray, dst: FloatArray, w: Int, h: Int, s: Int) {
        par(h) { y0, y1 ->
            for (y in y0 until y1) {
                val a = cl(y - 2 * s, h) * w; val b = cl(y - s, h) * w; val c = y * w
                val d = cl(y + s, h) * w; val e = cl(y + 2 * s, h) * w
                for (x in 0 until w) {
                    dst[c + x] = K[0] * src[a + x] + K[1] * src[b + x] + K[2] * src[c + x] + K[3] * src[d + x] + K[4] * src[e + x]
                }
            }
        }
    }

    /**
     * @param p vstup – bude prepísaný (použitý ako pracovná pamäť)
     * @param k prahy v násobkoch sigma pre jednotlivé škály
     * @param gains zosilnenie detailov pre škály (zaostrenie)
     * @param keep koľko pôvodného detailu ponechať (prirodzenejší vzhľad)
     */
    fun run(p: FloatArray, w: Int, h: Int, k: FloatArray, sigma: Float, gains: FloatArray?, keep: Float): FloatArray {
        val n = w * h
        var approx = p
        var smooth = FloatArray(n)
        val tmp = FloatArray(n)
        val out = FloatArray(n)
        for (j in k.indices) {
            val s = 1 shl j
            convH(approx, tmp, w, h, s)
            convV(tmp, smooth, w, h, s)
            val t = k[j] * sigma * NSTD[min(j, NSTD.size - 1)]
            val g = gains?.getOrNull(j) ?: 1f
            val ap = approx; val sm = smooth
            par(n) { a, b ->
                for (i in a until b) {
                    val d = ap[i] - sm[i]
                    val sd = if (d > t) d - t else if (d < -t) d + t else 0f
                    out[i] += (sd + keep * (d - sd)) * g
                }
            }
            val sw = approx; approx = smooth; smooth = sw
        }
        val ap = approx
        par(n) { a, b -> for (i in a until b) out[i] += ap[i] }
        return out
    }
}
