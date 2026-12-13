package sk.fold.photo

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.fold.photo.dsp.Adjust
import sk.fold.photo.dsp.Planes
import sk.fold.photo.dsp.Processor
import sk.fold.photo.dsp.Tone
import sk.fold.photo.dsp.Report
import sk.fold.photo.dsp.Settings
import kotlin.math.sqrt

class PhotoViewModel(app: Application) : AndroidViewModel(app) {
    private val cr = app.contentResolver

    var uris by mutableStateOf<List<Uri>>(emptyList()); private set
    var index by mutableIntStateOf(0); private set
    var original by mutableStateOf<Bitmap?>(null); private set
    var processed by mutableStateOf<Bitmap?>(null); private set
    var report by mutableStateOf<Report?>(null); private set
    var settings by mutableStateOf(Settings()); private set
    var busy by mutableStateOf(false); private set
    var progress by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<String?>(null)
    val thumbs = mutableStateMapOf<Uri, Bitmap>()
    /** Hodnoty, ktoré navrhla automatika pre aktuálnu fotku. */
    var autoAdj by mutableStateOf(Adjust()); private set

    private var job: Job? = null
    private var planes: Planes? = null
    private val tick = MutableStateFlow(0)

    init {
        // Rýchle prekresľovanie pri ťahaní posuvníkov – vždy len posledný stav.
        viewModelScope.launch(Dispatchers.Default) {
            tick.collect {
                val p = planes ?: return@collect
                val a = settings.adj
                val bmp = Processor.render(p, a)
                withContext(Dispatchers.Main) { if (planes === p) processed = bmp }
            }
        }
    }

    fun open(list: List<Uri>) {
        if (list.isEmpty()) return
        uris = list
        thumbs.clear()
        viewModelScope.launch(Dispatchers.IO) {
            for (u in list) runCatching { cr.loadThumbnail(u, Size(240, 240), null) }.getOrNull()?.let { thumbs[u] = it }
        }
        select(0)
    }

    fun select(i: Int) {
        index = i
        original = null; processed = null; report = null; planes = null
        job?.cancel()
        job = viewModelScope.launch {
            busy = true
            val bmp = withContext(Dispatchers.IO) { runCatching { decode(uris[i], PREVIEW_PIXELS) }.getOrNull() }
            if (bmp == null) { busy = false; message = "Fotku sa nepodarilo otvoriť"; return@launch }
            original = bmp
            clean(newPhoto = true)
        }
    }

    /** Zmena posuvníkov. Úpravy farieb a svetla sa prekreslia hneď, čistenie s oneskorením. */
    fun update(s: Settings) {
        val old = settings
        settings = s
        if (s.noise != old.noise || s.screen != old.screen || s.sharpen != old.sharpen) {
            job?.cancel()
            job = viewModelScope.launch { delay(250); clean(newPhoto = false) }
        } else if (s.adj != old.adj) {
            tick.value++
        }
    }

    fun setAdjust(a: Adjust) = update(settings.copy(adj = a.clamped()))

    /** Zapne/vypne automatiku. */
    fun setAuto(on: Boolean) = update(settings.copy(autoTone = on, adj = if (on) autoAdj else Adjust()))

    /** Všetko späť na automatické nastavenie. */
    fun resetAll() = update(Settings(adj = autoAdj))

    private suspend fun clean(newPhoto: Boolean) {
        val src = original ?: return
        busy = true
        val s = settings
        val (p, rep, auto) = withContext(Dispatchers.Default) {
            val (p, rep) = Processor.clean(src, s)
            Triple(p, rep, Tone.auto(p.r, p.g, p.b, p.w, p.h))
        }
        planes = p; report = rep
        if (newPhoto) {
            autoAdj = auto
            if (settings.autoTone) settings = settings.copy(adj = auto)
        }
        tick.value++
        busy = false
    }

    /** Spracuje fotky v plnom rozlíšení a uloží ich. */
    fun save(all: Boolean, onDone: (List<Uri>) -> Unit = {}) {
        if (progress != null) return
        val list = if (all) uris else listOfNotNull(uris.getOrNull(index))
        val s = settings
        val cur = uris.getOrNull(index)
        // ručné zmeny oproti automatike sa prenesú aj na ostatné fotky
        val delta = s.adj - autoAdj
        viewModelScope.launch {
            val saved = ArrayList<Uri>()
            for ((k, u) in list.withIndex()) {
                progress = if (list.size > 1) "Ukladám ${k + 1}/${list.size}…" else "Ukladám v plnom rozlíšení…"
                val res = withContext(Dispatchers.Default) { runCatching { processFull(u, s, if (u == cur) null else delta) } }
                res.getOrNull()?.let { saved.add(it) } ?: run { message = "Chyba: ${res.exceptionOrNull()?.message}" }
            }
            progress = null
            if (saved.isNotEmpty()) {
                message = if (saved.size == 1) "Uložené do Obrázky/FoldPhoto" else "Uložených ${saved.size} fotiek do Obrázky/FoldPhoto"
                onDone(saved)
            }
        }
    }

    /** [delta] null = presne aktuálne nastavenie, inak automatika fotky + delta. */
    private fun processFull(u: Uri, s: Settings, delta: Adjust?): Uri {
        var limit = FULL_PIXELS
        while (true) {
            try {
                val src = decode(u, limit)
                val (p, _) = Processor.clean(src, s)
                src.recycle()
                val a = when {
                    delta == null -> s.adj
                    s.autoTone -> (Tone.auto(p.r, p.g, p.b, p.w, p.h) + delta).clamped()
                    else -> s.adj
                }
                Tone.apply(p.r, p.g, p.b, p.w, p.h, a)
                val out = Processor.toBitmap(p)
                val uri = writeJpeg(out, u)
                out.recycle()
                return uri
            } catch (e: OutOfMemoryError) {
                System.gc()
                if (limit <= 4_000_000L) throw RuntimeException("málo pamäte")
                limit = limit * 6 / 10
            }
        }
    }

    private fun decode(u: Uri, maxPixels: Long): Bitmap {
        val src = ImageDecoder.createSource(cr, u)
        return ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            dec.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val px = info.size.width.toLong() * info.size.height
            if (px > maxPixels) {
                val f = sqrt(maxPixels.toDouble() / px)
                dec.setTargetSize((info.size.width * f).toInt().coerceAtLeast(1), (info.size.height * f).toInt().coerceAtLeast(1))
            }
        }
    }

    private fun displayName(u: Uri): String {
        val n = runCatching {
            cr.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "foto"
        return n.substringBeforeLast('.')
    }

    private fun writeJpeg(bmp: Bitmap, srcUri: Uri): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName(srcUri) + "_upravene.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FoldPhoto")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw RuntimeException("nedá sa vytvoriť súbor")
        cr.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        copyExif(srcUri, uri)
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        cr.update(uri, values, null, null)
        return uri
    }

    private fun copyExif(from: Uri, to: Uri) = runCatching {
        val src = cr.openInputStream(from)!!.use { ExifInterface(it) }
        cr.openFileDescriptor(to, "rw")!!.use { pfd ->
            val dst = ExifInterface(pfd.fileDescriptor)
            for (t in EXIF_TAGS) src.getAttribute(t)?.let { dst.setAttribute(t, it) }
            dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dst.saveAttributes()
        }
    }

    companion object {
        const val PREVIEW_PIXELS = 4_000_000L
        const val FULL_PIXELS = 12_600_000L
        private val EXIF_TAGS = listOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
        )
    }
}
