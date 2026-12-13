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
    val adj: Adjust = Adjust(),
)

/** Vyčistený obraz v rovinách RGB (sRGB 0..1). */
class Planes(val w: Int, val h: Int, val r: FloatArray, val g: FloatArray, val b: FloatArray) {
    fun copy() = Planes(w, h, r.copyOf(), g.copyOf(), b.copyOf())
}

data class Report(val sigmaY: Float, val sigmaC: Float, val peaks: Int)

object Processor {
    private const val ROWS = 64

    /** Celé spracovanie: čistenie + úpravy ([adj] dostane vyčistený obraz, napr. pre automatiku). */
    fun process(src: Bitmap, s: Settings, adj: (Planes) -> Adjust): Bitmap {
        val (p, _) = clean(src, s)
        Tone.apply(p.r, p.g, p.b, p.w, p.h, adj(p))
        return toBitmap(p)
    }

    /** Náhľad: úpravy na kópii vyčisteného obrazu. */
    fun render(p: Planes, a: Adjust): Bitmap {
        val c = p.copy()
        Tone.apply(c.r, c.g, c.b, c.w, c.h, a)
        return toBitmap(c)
    }

    /** Odstránenie rastra, šumu a zaostrenie. */
    fun clean(src: Bitmap, s: Settings): Pair<Planes, Report> {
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

        // YCbCr → RGB 0..1 (na mieste)
        val inv = 1f / 255f
        val yy = y; val bb = cb; val rr = cr
        par(n) { a, e ->
            for (i in a until e) {
                val l = yy[i]; val b0 = bb[i]; val r1 = rr[i]
                val r = (l + 1.402f * r1) * inv
                val g = (l - 0.344136f * b0 - 0.714136f * r1) * inv
                val b = (l + 1.772f * b0) * inv
                yy[i] = r.coerceIn(0f, 1f); bb[i] = g.coerceIn(0f, 1f); rr[i] = b.coerceIn(0f, 1f)
            }
        }
        return Planes(w, h, yy, bb, rr) to Report(sy, sc, peaks)
    }

    fun toBitmap(p: Planes): Bitmap {
        val w = p.w; val h = p.h
        val buf = IntArray(w * ROWS)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var r0 = 0
        while (r0 < h) {
            val rows = min(ROWS, h - r0)
            val o = r0 * w
            for (i in 0 until w * rows) {
                val r = c8(p.r[o + i] * 255f); val g = c8(p.g[o + i] * 255f); val b = c8(p.b[o + i] * 255f)
                buf[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(buf, 0, w, 0, r0, w, rows)
            r0 += rows
        }
        return out
    }

    private fun FloatArray.scaled(f: Float) = FloatArray(size) { this[it] * f }

    private fun c8(v: Float): Int = v.roundToInt().coerceIn(0, 255)
}
