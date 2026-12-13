package sk.fold.photo.dsp

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Settings(
    val noise: Float = 1f,      // 0..2
    val screen: Float = 0.6f,   // 0..1
    val sharpen: Float = 0.3f,  // 0..1
    val autoTone: Boolean = true,
)

data class Report(val sigmaY: Float, val sigmaC: Float, val peaks: Int)

object Processor {
    private const val ROWS = 64

    fun process(src: Bitmap, s: Settings): Pair<Bitmap, Report> {
        val w = src.width; val h = src.height; val n = w * h
        var y = FloatArray(n); var cb = FloatArray(n); var cr = FloatArray(n)
        val buf = IntArray(w * ROWS)
        var r0 = 0
        while (r0 < h) {
            val rows = min(ROWS, h - r0)
            src.getPixels(buf, 0, w, 0, r0, w, rows)
            val o = r0 * w
            for (i in 0 until w * rows) {
                val c = buf[i]
                val r = ((c shr 16) and 255).toFloat(); val g = ((c shr 8) and 255).toFloat(); val b = (c and 255).toFloat()
                y[o + i] = 0.299f * r + 0.587f * g + 0.114f * b
                cb[o + i] = -0.168736f * r - 0.331264f * g + 0.5f * b
                cr[o + i] = 0.5f * r - 0.418688f * g - 0.081312f * b
            }
            r0 += rows
        }

        // 1) raster
        var peaks = 0
        val mask = Descreen.detect(arrayOf(y, cb, cr), w, h, s.screen)
        if (mask != null) {
            peaks = mask.peaks
            y = Descreen.apply(y, w, h, mask)
            cb = Descreen.apply(cb, w, h, mask)
            cr = Descreen.apply(cr, w, h, mask)
        }

        // 2) šum
        val sy = Denoise.estimateSigma(y, w, h)
        val sc = max(Denoise.estimateSigma(cb, w, h), Denoise.estimateSigma(cr, w, h))
        val nz = s.noise
        val gains = floatArrayOf(1f + s.sharpen, 1f + s.sharpen * 0.6f, 1f + s.sharpen * 0.2f)
        if (nz > 0.01f || s.sharpen > 0.01f) {
            y = Denoise.run(y, w, h, floatArrayOf(2.2f, 1.6f, 1.0f, 0.6f).scaled(nz), sy, gains, 0.12f)
        }
        if (nz > 0.01f) {
            val kc = floatArrayOf(3f, 3f, 2.5f, 2f, 1.5f).scaled(nz)
            cb = Denoise.run(cb, w, h, kc, max(sc, sy * 0.5f), null, 0.05f)
            cr = Denoise.run(cr, w, h, kc, max(sc, sy * 0.5f), null, 0.05f)
        }

        // 3) farby a kontrast
        if (s.autoTone) autoTone(y, cb, cr)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        r0 = 0
        while (r0 < h) {
            val rows = min(ROWS, h - r0)
            val o = r0 * w
            for (i in 0 until w * rows) {
                val yy = y[o + i]; val b0 = cb[o + i]; val r1 = cr[o + i]
                val r = c8(yy + 1.402f * r1)
                val g = c8(yy - 0.344136f * b0 - 0.714136f * r1)
                val b = c8(yy + 1.772f * b0)
                buf[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(buf, 0, w, 0, r0, w, rows)
            r0 += rows
        }
        return out to Report(sy, sc, peaks)
    }

    private fun FloatArray.scaled(f: Float) = FloatArray(size) { this[it] * f }

    private fun c8(v: Float): Int = v.roundToInt().coerceIn(0, 255)

    private fun autoTone(y: FloatArray, cb: FloatArray, cr: FloatArray) {
        val bins = 1024
        val hist = IntArray(bins)
        val n = y.size
        val step = max(1, n / 2_000_000)
        var cnt = 0; var sb = 0.0; var sr = 0.0; var cm = 0
        var i = 0
        while (i < n) {
            val v = y[i]
            hist[((v / 256f) * bins).toInt().coerceIn(0, bins - 1)]++
            cnt++
            if (v > 40f && v < 220f) { sb += cb[i]; sr += cr[i]; cm++ }
            i += step
        }
        fun pct(p: Float): Float {
            val target = (cnt * p).toInt(); var acc = 0
            for (b in 0 until bins) { acc += hist[b]; if (acc > target) return b * 256f / bins }
            return 255f
        }
        val lo = min(pct(0.002f), 25f)
        val hi = max(pct(0.998f), 215f)
        val scale = if (hi - lo > 10f) 255f / (hi - lo) else 1f
        val off = if (hi - lo > 10f) lo else 0f
        val mb = if (cm > 0) (sb / cm).toFloat() * 0.35f else 0f
        val mr = if (cm > 0) (sr / cm).toFloat() * 0.35f else 0f
        par(n) { a, b ->
            for (k in a until b) {
                y[k] = (y[k] - off) * scale
                cb[k] = (cb[k] - mb) * 1.06f
                cr[k] = (cr[k] - mr) * 1.06f
            }
        }
    }
}
