package sk.fold.photo.dsp

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/** Ručné úpravy v štýle Lightroomu. Všetko -100..100, expozícia v EV (-3..3). */
data class Adjust(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val temp: Float = 0f,
    val tint: Float = 0f,
    val vibrance: Float = 0f,
    val saturation: Float = 0f,
    val clarity: Float = 0f,
    val dehaze: Float = 0f,
    val texture: Float = 0f,
) {
    private fun zip(o: Adjust, f: (Float, Float) -> Float) = Adjust(
        f(exposure, o.exposure), f(contrast, o.contrast), f(highlights, o.highlights), f(shadows, o.shadows),
        f(whites, o.whites), f(blacks, o.blacks), f(temp, o.temp), f(tint, o.tint), f(vibrance, o.vibrance),
        f(saturation, o.saturation), f(clarity, o.clarity), f(dehaze, o.dehaze), f(texture, o.texture),
    )
    operator fun plus(o: Adjust) = zip(o) { a, b -> a + b }
    operator fun minus(o: Adjust) = zip(o) { a, b -> a - b }
    fun clamped() = zip(this) { a, _ -> a.coerceIn(-100f, 100f) }.copy(exposure = exposure.coerceIn(-3f, 3f))
}

/** Malá mriežka (zmenšený obraz) s bilineárnym vzorkovaním. */
private class Grid(val w: Int, val h: Int, val d: FloatArray = FloatArray(w * h)) {
    fun blur(r: Int, times: Int = 3): Grid {
        if (r <= 0) return this
        val t = FloatArray(d.size)
        repeat(times) {
            for (y in 0 until h) {
                val o = y * w
                for (x in 0 until w) {
                    var s = 0f
                    for (k in -r..r) s += d[o + (x + k).coerceIn(0, w - 1)]
                    t[o + x] = s / (2 * r + 1)
                }
            }
            for (y in 0 until h) for (x in 0 until w) {
                var s = 0f
                for (k in -r..r) s += t[(y + k).coerceIn(0, h - 1) * w + x]
                d[y * w + x] = s / (2 * r + 1)
            }
        }
        return this
    }

    fun minFilter(r: Int): Grid {
        val t = FloatArray(d.size)
        for (y in 0 until h) for (x in 0 until w) {
            var m = Float.MAX_VALUE
            for (k in -r..r) m = min(m, d[y * w + (x + k).coerceIn(0, w - 1)])
            t[y * w + x] = m
        }
        for (y in 0 until h) for (x in 0 until w) {
            var m = Float.MAX_VALUE
            for (k in -r..r) m = min(m, t[(y + k).coerceIn(0, h - 1) * w + x])
            d[y * w + x] = m
        }
        return this
    }
}

/** Prevod súradníc plného obrazu do mriežky. */
private class Sampler(val g: Grid, fullW: Int, fullH: Int) {
    private val sx = g.w.toFloat() / fullW
    private val sy = g.h.toFloat() / fullH
    fun at(x: Int, y: Int): Float {
        val gx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (g.w - 1).toFloat())
        val gy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (g.h - 1).toFloat())
        val x0 = gx.toInt(); val y0 = gy.toInt()
        val x1 = min(x0 + 1, g.w - 1); val y1 = min(y0 + 1, g.h - 1)
        val fx = gx - x0; val fy = gy - y0
        val d = g.d; val w = g.w
        val a = d[y0 * w + x0] + (d[y0 * w + x1] - d[y0 * w + x0]) * fx
        val b = d[y1 * w + x0] + (d[y1 * w + x1] - d[y1 * w + x0]) * fx
        return a + (b - a) * fy
    }
}

object Tone {
    // ---------- sRGB ----------
    fun toLin(v: Float): Float = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    fun toGam(v: Float): Float = if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f

    private fun lum(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

    /** Zmenší obraz blokovým priemerom tak, aby dlhšia strana mala ~[target] bodov. */
    private fun downsample(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int, target: Int,
                           f: (Float, Float, Float) -> Float): Grid {
        val k = max(1, (max(w, h) + target - 1) / target)
        val gw = (w + k - 1) / k; val gh = (h + k - 1) / k
        val grid = Grid(gw, gh)
        par(gh) { a, bb ->
            for (gy in a until bb) {
                val y0 = gy * k; val y1 = min(h, y0 + k)
                for (gx in 0 until gw) {
                    val x0 = gx * k; val x1 = min(w, x0 + k)
                    var s = 0f; var c = 0
                    for (y in y0 until y1) { val o = y * w; for (x in x0 until x1) { val i = o + x; s += f(r[i], g[i], b[i]); c++ } }
                    grid.d[gy * gw + gx] = s / c
                }
            }
        }
        return grid
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f); return t * t * (3 - 2 * t)
    }

    /** Aplikuje úpravy na roviny r,g,b (sRGB 0..1) – prepíše ich. */
    fun apply(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int, a: Adjust) {
        val n = w * h

        // ---- 1) dehaze (model atmosférického rozptylu, dark channel prior) ----
        if (abs(a.dehaze) > 0.5f) dehaze(r, g, b, w, h, a.dehaze / 100f)

        // ---- 2) vyváženie bielej + expozícia (lineárne svetlo) cez LUT ----
        val tk = a.temp / 100f; val tn = a.tint / 100f
        var gr = 2f.pow(tk * 0.45f); var gg = 2f.pow(-tn * 0.35f); var gb = 2f.pow(-tk * 0.45f)
        val nl = 0.2126f * gr + 0.7152f * gg + 0.0722f * gb; gr /= nl; gg /= nl; gb /= nl
        val ev = 2f.pow(a.exposure)
        val lr = lut(gr * ev); val lg = lut(gg * ev); val lb = lut(gb * ev)
        par(n) { s, e ->
            for (i in s until e) { r[i] = look(lr, r[i]); g[i] = look(lg, g[i]); b[i] = look(lb, b[i]) }
        }

        // ---- 3) tónové krivky, lokálny kontrast, farby ----
        val hs = abs(a.highlights) > 0.5f || abs(a.shadows) > 0.5f
        val base = if (hs) Sampler(downsample(r, g, b, w, h, 96, ::lum).blur(4), w, h) else null
        val cl = a.clarity / 100f
        val clar = if (abs(cl) > 0.005f) Sampler(downsample(r, g, b, w, h, 320, ::lum).blur(2), w, h) else null
        val tx = a.texture / 100f
        val fine = if (abs(tx) > 0.005f) fineBlur(r, g, b, w, h) else null

        val bp = -a.blacks / 100f * 0.25f
        val wp = 1f - a.whites / 100f * 0.25f
        val sh = a.shadows / 100f; val hl = a.highlights / 100f
        val ct = a.contrast / 100f
        val cg = if (ct >= 0) 1f + ct * 0.9f else 1f / (1f - ct * 0.9f)
        val pv = 0.45f
        val vib = a.vibrance / 100f; val sat = 1f + a.saturation / 100f

        par(h) { y0, y1 ->
            for (y in y0 until y1) {
                val o = y * w
                for (x in 0 until w) {
                    val i = o + x
                    var rr = r[i]; var gg2 = g[i]; var bb = b[i]
                    val l0 = lum(rr, gg2, bb)
                    var l = l0
                    // úrovne
                    l = (l - bp) / (wp - bp)
                    if (l < 0f) l = 0f
                    // svetlá / tiene (maska z rozmazaného jasu → menej halo)
                    if (base != null) {
                        val m = 0.5f * l0 + 0.5f * base.at(x, y)
                        val lc = l.coerceIn(0f, 1f)
                        if (sh != 0f) {
                            val wS = 1f - smoothstep(0.05f, 0.6f, m)
                            lc.let { l = it.pow(2f.pow(-sh * 1.3f * wS)) }
                        }
                        if (hl != 0f) {
                            val wH = smoothstep(0.4f, 0.95f, m)
                            val lc2 = l.coerceIn(0f, 1f)
                            l = 1f - (1f - lc2).pow(2f.pow(hl * 1.3f * wH))
                        }
                    }
                    // kontrast – S krivka okolo pivotu
                    if (cg != 1f) {
                        val lc = l.coerceIn(0f, 1f)
                        l = if (lc < pv) pv * (lc / pv).pow(cg) else 1f - (1f - pv) * ((1f - lc) / (1f - pv)).pow(cg)
                    }
                    // clarity (stredné tóny) a texture (jemné detaily)
                    if (clar != null) {
                        val d = l0 - clar.at(x, y)
                        val mid = (4f * l * (1f - l)).coerceIn(0f, 1f)
                        l += cl * 1.1f * d * mid
                    }
                    if (fine != null) l += tx * 1.6f * (l0 - fine[i])
                    // prenos zmeny jasu na RGB (zachová odtieň)
                    if (l0 > 0.02f) {
                        val k = max(l, 0f) / l0; rr *= k; gg2 *= k; bb *= k
                    } else {
                        val d = l - l0; rr += d; gg2 += d; bb += d
                    }
                    // vibrance / saturácia
                    if (vib != 0f || sat != 1f) {
                        val lm = lum(rr, gg2, bb)
                        val mxc = max(rr, max(gg2, bb)); val mnc = min(rr, min(gg2, bb))
                        val s0 = if (mxc > 1e-4f) ((mxc - mnc) / mxc).coerceIn(0f, 1f) else 0f
                        // ochrana pleti (r > g > b, mierne nasýtená)
                        val skin = rr > gg2 && gg2 > bb && s0 in 0.12f..0.65f
                        var f = sat
                        if (vib != 0f) {
                            val v = vib * (if (vib > 0) (1f - s0) * (1f - s0) else 1f) * (if (skin && vib > 0) 0.45f else 1f)
                            f *= 1f + v * 1.5f
                        }
                        rr = lm + (rr - lm) * f; gg2 = lm + (gg2 - lm) * f; bb = lm + (bb - lm) * f
                    }
                    // orezanie do gamutu cez znižovanie sýtosti
                    val lm = lum(rr, gg2, bb).coerceIn(0f, 1f)
                    val hi = max(rr, max(gg2, bb)); val lo = min(rr, min(gg2, bb))
                    var k = 1f
                    if (hi > 1f && hi - lm > 1e-5f) k = min(k, (1f - lm) / (hi - lm))
                    if (lo < 0f && lm - lo > 1e-5f) k = min(k, lm / (lm - lo))
                    if (k < 1f) { rr = lm + (rr - lm) * k; gg2 = lm + (gg2 - lm) * k; bb = lm + (bb - lm) * k }
                    r[i] = rr.coerceIn(0f, 1f); g[i] = gg2.coerceIn(0f, 1f); b[i] = bb.coerceIn(0f, 1f)
                }
            }
        }
    }

    private const val LUT_N = 1024
    private fun lut(gain: Float) = FloatArray(LUT_N + 1) { j ->
        var v = toLin(j.toFloat() / LUT_N) * gain
        if (gain > 1.001f && v > 0.75f) v = 0.75f + 0.25f * tanh((v - 0.75f) / 0.25f)
        toGam(v.coerceIn(0f, 1f))
    }

    private fun look(t: FloatArray, v: Float): Float {
        val f = v.coerceIn(0f, 1f) * LUT_N
        val i = min(f.toInt(), LUT_N - 1)
        return t[i] + (t[i + 1] - t[i]) * (f - i)
    }

    /** Jas rozmazaný malým polomerom v plnom rozlíšení (pre Texture). */
    private fun fineBlur(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int): FloatArray {
        val n = w * h
        val l = FloatArray(n); val t = FloatArray(n)
        par(n) { s, e -> for (i in s until e) l[i] = lum(r[i], g[i], b[i]) }
        val rad = max(1, (max(w, h) / 1200f).roundToInt())
        val norm = 1f / (2 * rad + 1)
        par(h) { y0, y1 ->
            for (y in y0 until y1) {
                val o = y * w
                for (x in 0 until w) {
                    var s = 0f
                    for (k in -rad..rad) s += l[o + (x + k).coerceIn(0, w - 1)]
                    t[o + x] = s * norm
                }
            }
        }
        par(h) { y0, y1 ->
            for (y in y0 until y1) for (x in 0 until w) {
                var s = 0f
                for (k in -rad..rad) s += t[(y + k).coerceIn(0, h - 1) * w + x]
                l[y * w + x] = s * norm
            }
        }
        return l
    }

    private fun dehaze(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int, amt: Float) {
        val n = w * h
        // atmosférické svetlo A – priemer najjasnejších blokov tmavého kanála
        val dark = downsample(r, g, b, w, h, 240) { x, y, z -> min(x, min(y, z)) }
        val cr = downsample(r, g, b, w, h, 240) { x, _, _ -> x }
        val cg = downsample(r, g, b, w, h, 240) { _, y, _ -> y }
        val cb = downsample(r, g, b, w, h, 240) { _, _, z -> z }
        val idx = dark.d.indices.sortedByDescending { dark.d[it] }
        val top = max(1, idx.size / 200)
        var ar = 0f; var ag = 0f; var ab = 0f
        for (j in 0 until top) { val q = idx[j]; ar += cr.d[q]; ag += cg.d[q]; ab += cb.d[q] }
        ar /= top; ag /= top; ab /= top
        val am = (ar + ag + ab) / 3f
        // farbu hmly berieme len čiastočne – bezpečnejšie pri farebných scénach
        ar = (0.6f * ar + 0.4f * am).coerceIn(0.65f, 1f)
        ag = (0.6f * ag + 0.4f * am).coerceIn(0.65f, 1f)
        ab = (0.6f * ab + 0.4f * am).coerceIn(0.65f, 1f)

        if (amt < 0f) {
            val k = -amt * 0.6f
            par(n) { s, e ->
                for (i in s until e) { r[i] += (ar - r[i]) * k; g[i] += (ag - g[i]) * k; b[i] += (ab - b[i]) * k }
            }
            return
        }
        // priepustnosť t = 1 - ω·dark(I/A)
        val dn = downsample(r, g, b, w, h, 240) { x, y, z -> min(x / ar, min(y / ag, z / ab)) }
        dn.minFilter(2).blur(3)
        val om = 0.95f * amt
        for (j in dn.d.indices) dn.d[j] = max(1f - om * dn.d[j], 0.3f)
        val t = Sampler(dn, w, h)
        par(h) { y0, y1 ->
            for (y in y0 until y1) {
                val o = y * w
                for (x in 0 until w) {
                    val i = o + x
                    val inv = 1f / t.at(x, y)
                    r[i] = (r[i] - ar) * inv + ar
                    g[i] = (g[i] - ag) * inv + ag
                    b[i] = (b[i] - ab) * inv + ab
                }
            }
        }
    }

    // ---------- automatika ----------

    /** Navrhne úpravy podobne ako tlačidlo Auto v Lightroome (na zmenšenine). */
    fun auto(r: FloatArray, g: FloatArray, b: FloatArray, w: Int, h: Int): Adjust {
        val k = max(1, (max(w, h) + 479) / 480)
        val tw = (w + k - 1) / k; val th = (h + k - 1) / k
        val sr = downsample(r, g, b, w, h, 480) { x, _, _ -> x }.d
        val sg = downsample(r, g, b, w, h, 480) { _, y, _ -> y }.d
        val sb = downsample(r, g, b, w, h, 480) { _, _, z -> z }.d
        val tn = tw * th

        fun render(a: Adjust): Triple<FloatArray, FloatArray, FloatArray> {
            val x = sr.copyOf(); val y = sg.copyOf(); val z = sb.copyOf()
            apply(x, y, z, tw, th, a)
            return Triple(x, y, z)
        }
        fun pct(v: FloatArray, p: Float): Float { val s = v.copyOf(); s.sort(); return s[((s.size - 1) * p).toInt()] }

        // 1) hmla: aké svetlé sú „najtmavšie“ kanály
        val dc = FloatArray(tn) { min(sr[it], min(sg[it], sb[it])) }
        val dLow = pct(dc, 0.01f)
        var satSum = 0.0; var satN = 0
        for (i in 0 until tn) {
            val mx = max(sr[i], max(sg[i], sb[i]))
            if (mx > 0.05f) { satSum += (mx - dc[i]) / mx; satN++ }
        }
        val sat0 = if (satN > 0) (satSum / satN).toFloat() else 0f
        // hmla = svetlé najtmavšie miesta a zároveň vyblednuté farby
        val haze = (dLow - 0.06f) * 3f * (1.6f - 2f * sat0).coerceIn(0f, 1f)
        var a = Adjust(dehaze = (haze * 100f).coerceIn(0f, 70f).round())

        // 2) vyváženie bielej – šedý svet v stredných tónoch, mierne do tepla
        run {
            val (x, y, z) = render(a)
            var mr = 0.0; var mg = 0.0; var mb = 0.0; var c = 0
            for (i in 0 until tn) {
                val l = lum(x[i], y[i], z[i])
                if (l in 0.15f..0.9f) { mr += toLin(x[i]); mg += toLin(y[i]); mb += toLin(z[i]); c++ }
            }
            if (c > 50) {
                val temp = 100f * 0.15f / 0.9f * log2((mb / mr).toFloat()) + 14f
                val tint = -100f * 0.25f / 0.35f * log2((((mr + mb) / 2) / mg).toFloat())
                a = a.copy(temp = temp.coerceIn(-12f, 30f).round(), tint = tint.coerceIn(-12f, 12f).round())
            }
        }

        // 3) čierne/biele body → expozícia → znova body (navzájom sa ovplyvňujú)
        fun levels() {
            val (x, y, z) = render(a)
            val l = FloatArray(tn) { lum(x[it], y[it], z[it]) }
            val lo = pct(l, 0.005f)
            val hi = pct(FloatArray(tn) { max(x[it], max(y[it], z[it])) }, 0.99f)
            val blacks = a.blacks - (lo - 0.03f) / 0.25f * 100f * 0.9f
            val whites = a.whites + (0.96f - hi) / 0.25f * 100f * 0.8f
            a = a.copy(blacks = blacks.coerceIn(-70f, 25f).round(), whites = whites.coerceIn(-30f, 100f).round())
        }
        fun expo() {
            val (x, y, z) = render(a)
            val l = FloatArray(tn) { lum(x[it], y[it], z[it]) }
            val med = max(pct(l, 0.5f), 0.02f)
            val tgt = med.coerceIn(0.40f, 0.60f)
            val evv = a.exposure + log2(toLin(tgt) / toLin(med)) * 0.7f
            a = a.copy(exposure = ((evv.coerceIn(-1.2f, 1.5f)) * 20).roundToInt() / 20f)
        }
        levels(); expo(); levels(); expo()

        // 4) svetlá a tiene
        run {
            val (x, y, z) = render(a)
            val l = FloatArray(tn) { lum(x[it], y[it], z[it]) }
            var bright = 0; var dark = 0
            for (v in l) { if (v > 0.93f) bright++; if (v < 0.12f) dark++ }
            val highlights = -(bright.toFloat() / tn * 500f)
            val shadows = (dark.toFloat() / tn - 0.08f) * 220f
            a = a.copy(highlights = highlights.coerceIn(-40f, 0f).round(), shadows = shadows.coerceIn(0f, 40f).round())
        }

        // 5) kontrast podľa rozptylu jasu
        run {
            val (x, y, z) = render(a)
            var s = 0.0; var s2 = 0.0
            for (i in 0 until tn) { val v = lum(x[i], y[i], z[i]).toDouble(); s += v; s2 += v * v }
            val m = s / tn; val sd = sqrt(max(0.0, s2 / tn - m * m)).toFloat()
            a = a.copy(contrast = ((0.23f - sd) * 260f).coerceIn(-5f, 35f).round())
        }

        // 6) živosť farieb podľa priemernej sýtosti
        run {
            val (x, y, z) = render(a)
            var s = 0.0
            for (i in 0 until tn) {
                val mx = max(x[i], max(y[i], z[i])); val mn = min(x[i], min(y[i], z[i]))
                if (mx > 0.05f) s += (mx - mn) / mx
            }
            val ms = (s / tn).toFloat()
            a = a.copy(
                vibrance = ((0.42f - ms) * 220f).coerceIn(0f, 55f).round(),
                saturation = ((0.30f - ms) * 60f).coerceIn(0f, 10f).round(),
            )
        }

        // 7) jemné lokálne dotiahnutie detailov
        a = a.copy(clarity = (8f + a.dehaze * 0.15f).round(), texture = 8f)
        return a
    }

    private fun Float.round() = roundToInt().toFloat()
    private fun log2(v: Float) = (ln(max(v, 1e-6f).toDouble()) / ln(2.0)).toFloat()
}
