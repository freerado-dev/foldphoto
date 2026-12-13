package sk.fold.photo.dsp

import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Paralelný cyklus cez rozsah [0, n) rozdelený na kúsky. */
inline fun par(n: Int, crossinline body: (Int, Int) -> Unit) {
    if (n <= 0) return
    val chunks = min(n, Runtime.getRuntime().availableProcessors() * 4)
    IntStream.range(0, chunks).parallel().forEach { c ->
        body((n.toLong() * c / chunks).toInt(), (n.toLong() * (c + 1) / chunks).toInt())
    }
}

/** Radix-2 FFT pre štvorcové bloky n×n. Nie je thread-safe – každé vlákno má svoju inštanciu. */
class Fft(val n: Int) {
    private val levels = 31 - Integer.numberOfLeadingZeros(n)
    private val cosT = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2.0 * PI * it / n).toFloat() }
    private val rev = IntArray(n) { Integer.reverse(it) ushr (32 - levels) }
    private val bRe = FloatArray(n)
    private val bIm = FloatArray(n)
    val re = FloatArray(n * n)
    val im = FloatArray(n * n)

    private fun fft1(re: FloatArray, im: FloatArray, inverse: Boolean) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val c = cosT[k]
                    val s = if (inverse) sinT[k] else -sinT[k]
                    val l = j + half
                    val tre = re[l] * c - im[l] * s
                    val tim = re[l] * s + im[l] * c
                    re[l] = re[j] - tre; im[l] = im[j] - tim
                    re[j] += tre; im[j] += tim
                    k += step
                }
                i += size
            }
            size *= 2
        }
        if (inverse) {
            val f = 1f / n
            for (i in 0 until n) { re[i] *= f; im[i] *= f }
        }
    }

    /** 2D FFT nad poľami re/im (row-major n×n). */
    fun fft2(inverse: Boolean) {
        for (r in 0 until n) {
            val o = r * n
            System.arraycopy(re, o, bRe, 0, n); System.arraycopy(im, o, bIm, 0, n)
            fft1(bRe, bIm, inverse)
            System.arraycopy(bRe, 0, re, o, n); System.arraycopy(bIm, 0, im, o, n)
        }
        for (c in 0 until n) {
            var o = c
            for (r in 0 until n) { bRe[r] = re[o]; bIm[r] = im[o]; o += n }
            fft1(bRe, bIm, inverse)
            o = c
            for (r in 0 until n) { re[o] = bRe[r]; im[o] = bIm[r]; o += n }
        }
    }
}
