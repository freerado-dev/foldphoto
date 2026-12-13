package sk.fold.photo.dsp

import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Odstránenie rastra (tlačový raster, moaré, mriežka displeja).
 * Raster sa vo frekvenčnom spektre prejaví ako ostré periodické vrcholy.
 * Tie automaticky nájdeme v priemernom spektre celej fotky a utlmíme ich
 * notch filtrom v prekrývajúcich sa blokoch 256×256.
 */
object Descreen {
    const val N = 256
    private const val STEP = N / 2
    private const val MASK = N - 1
    private const val RMIN = 9f            // nižšie frekvencie (obsah obrazu) nechávame
    private val win = FloatArray(N) { sin(PI * it / N).toFloat() } // sqrt-Hann, 50 % prekryv = 1
    private val tl = ThreadLocal.withInitial { Fft(N) }

    class Mask(val a: FloatArray, val peaks: Int)

    private fun reflect(i: Int, n: Int): Int {
        var x = i
        if (x < 0) x = -x - 1
        if (x >= n) x = 2 * n - x - 1
        return x.coerceIn(0, n - 1)
    }

    private fun signed(i: Int) = if (i < N / 2) i else i - N

    fun detect(planes: Array<FloatArray>, w: Int, h: Int, strength: Float): Mask? {
        if (strength <= 0.01f || w < N || h < N) return null
        // Rozmiestnenie vzorkovacích blokov (max ~10×10)
        val nx = min(10, w / N); val ny = min(10, h / N)
        val tiles = ArrayList<IntArray>()
        for (j in 0 until ny) for (i in 0 until nx) {
            val x0 = if (nx == 1) (w - N) / 2 else (w - N) * i / (nx - 1)
            val y0 = if (ny == 1) (h - N) / 2 else (h - N) * j / (ny - 1)
            tiles.add(intArrayOf(x0, y0))
        }
        val accY = DoubleArray(N * N)
        val accC = DoubleArray(N * N)
        val lock = Any()
        IntStream.range(0, tiles.size).parallel().forEach { t ->
            val (x0, y0) = tiles[t].let { it[0] to it[1] }
            val f = tl.get()
            val locY = FloatArray(N * N); val locC = FloatArray(N * N)
            for (c in planes.indices) {
                val p = planes[c]
                var mean = 0.0
                for (y in 0 until N) { val o = (y0 + y) * w + x0; for (x in 0 until N) mean += p[o + x] }
                val m = (mean / (N * N)).toFloat()
                for (y in 0 until N) {
                    val o = (y0 + y) * w + x0
                    val wy = win[y] * win[y]
                    for (x in 0 until N) {
                        f.re[y * N + x] = (p[o + x] - m) * wy * win[x] * win[x]
                        f.im[y * N + x] = 0f
                    }
                }
                f.fft2(false)
                val dst = if (c == 0) locY else locC
                for (i in 0 until N * N) dst[i] += f.re[i] * f.re[i] + f.im[i] * f.im[i]
            }
            synchronized(lock) {
                for (i in 0 until N * N) { accY[i] += locY[i].toDouble(); accC[i] += locC[i].toDouble() }
            }
        }
        val thr = 3.4f - 1.8f * strength
        val peaks = ArrayList<FloatArray>()
        peaks.addAll(findPeaks(accY, thr))
        if (planes.size > 1) peaks.addAll(findPeaks(accC, thr + 0.3f))
        if (peaks.isEmpty()) return null
        peaks.sortByDescending { it[2] }
        val use = peaks.take(400)
        val a = FloatArray(N * N) { 1f }
        val sg = 1.5f
        for (p in use) {
            val u0 = p[0].toInt(); val v0 = p[1].toInt()
            val depth = (1f - exp(-p[2] / 2f)).coerceIn(0f, 0.97f) * min(1f, 0.5f + strength)
            for (dv in -4..4) for (du in -4..4) {
                val g = exp(-(du * du + dv * dv) / (2f * sg * sg))
                val idx = ((v0 + dv) and MASK) * N + ((u0 + du) and MASK)
                a[idx] *= 1f - depth * g
            }
        }
        return Mask(a, use.size)
    }

    /** Vráti zoznam vrcholov [u, v, prevýšenie] v logaritmickom spektre. */
    private fun findPeaks(pow: DoubleArray, thr: Float): List<FloatArray> {
        var mx = 0.0
        for (v in pow) if (v > mx) mx = v
        if (mx <= 0.0) return emptyList()
        val eps = mx * 1e-9
        val l = FloatArray(N * N) { ln(pow[it] + eps).toFloat() }
        val out = ArrayList<FloatArray>()
        val lock = Any()
        par(N) { v0, v1 ->
            val buf = FloatArray(72)
            for (v in v0 until v1) for (u in 0 until N) {
                val fu = signed(u); val fv = signed(v)
                if (hypot(fu.toFloat(), fv.toFloat()) < RMIN) continue
                val c = l[v * N + u]
                // lokálne maximum
                var isMax = true
                loop@ for (dv in -1..1) for (du in -1..1) {
                    if (du == 0 && dv == 0) continue
                    if (l[((v + dv) and MASK) * N + ((u + du) and MASK)] > c) { isMax = false; break@loop }
                }
                if (!isMax) continue
                var k = 0
                for (dv in -4..4) for (du in -4..4) {
                    if (abs(du) <= 1 && abs(dv) <= 1) continue
                    buf[k++] = l[((v + dv) and MASK) * N + ((u + du) and MASK)]
                }
                buf.sort()
                val base = (buf[35] + buf[36]) / 2f
                val e = c - base
                val t = thr + if (abs(fu) <= 1 || abs(fv) <= 1) 1.5f else 0f
                if (e > t) synchronized(lock) { out.add(floatArrayOf(u.toFloat(), v.toFloat(), e)) }
            }
        }
        return out
    }

    /** Aplikuje masku na jeden kanál, vráti nové pole. */
    fun apply(p: FloatArray, w: Int, h: Int, mask: Mask): FloatArray {
        val out = FloatArray(w * h)
        val xs = ArrayList<Int>(); run { var x = -STEP; while (x < w) { xs.add(x); x += STEP } }
        val ys = ArrayList<Int>(); run { var y = -STEP; while (y < h) { ys.add(y); y += STEP } }
        val a = mask.a
        for (parity in 0..1) {
            val rows = ys.indices.filter { it % 2 == parity }
            // Riadky blokov s rovnakou paritou sa neprekrývajú → bezpečne paralelne
            IntStream.range(0, rows.size).parallel().forEach { r ->
                val y0 = ys[rows[r]]
                val f = tl.get()
                for (x0 in xs) {
                    for (y in 0 until N) {
                        val sy = reflect(y0 + y, h) * w
                        val wy = win[y]
                        for (x in 0 until N) {
                            f.re[y * N + x] = p[sy + reflect(x0 + x, w)] * wy * win[x]
                            f.im[y * N + x] = 0f
                        }
                    }
                    f.fft2(false)
                    for (i in 0 until N * N) { f.re[i] *= a[i]; f.im[i] *= a[i] }
                    f.fft2(true)
                    for (y in max(0, -y0) until min(N, h - y0)) {
                        val oy = (y0 + y) * w
                        val wy = win[y]
                        for (x in max(0, -x0) until min(N, w - x0)) {
                            out[oy + x0 + x] += f.re[y * N + x] * wy * win[x]
                        }
                    }
                }
            }
        }
        return out
    }
}
