package sk.fold.photo.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import sk.fold.photo.PhotoViewModel
import androidx.compose.runtime.saveable.rememberSaveable
import sk.fold.photo.dsp.Adjust
import sk.fold.photo.dsp.Report
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private val Accent = Color(0xFF7FB2FF)
private val Panel = Color(0x22FFFFFF)

@Composable
fun FoldPhotoApp(vm: PhotoViewModel, onPick: () -> Unit, onShare: (List<Uri>) -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, secondary = Color(0xFFFFD27F))) {
        val snack = remember { SnackbarHostState() }
        LaunchedEffect(vm.message) {
            vm.message?.let { snack.showSnackbar(it); vm.message = null }
        }
        Box(
            Modifier.fillMaxSize()
                .background(Brush.linearGradient(listOf(Color(0xFF16213A), Color(0xFF0A0E1A))))
                .safeDrawingPadding()
        ) {
            if (vm.uris.isEmpty()) Empty(onPick)
            else Editor(vm, onPick, onShare)
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
            vm.progress?.let { p ->
                Box(Modifier.fillMaxSize().background(Color(0xAA000000)).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text(p, color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun Empty(onPick: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.AutoFixHigh, null, tint = Accent, modifier = Modifier.size(72.dp))
        Spacer(Modifier.height(16.dp))
        Text("Fold Photo", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.height(8.dp))
        Text("Automaticky odstráni opar, šum a raster a doladí farby.", color = Color(0xFFB8C2D8))
        Spacer(Modifier.height(32.dp))
        Button(onClick = onPick, contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp)) {
            Icon(Icons.Default.PhotoLibrary, null); Spacer(Modifier.width(10.dp)); Text("Vybrať fotky", fontSize = 17.sp)
        }
        Spacer(Modifier.height(12.dp))
        Text("Alebo v Galérii: Zdieľať → Fold Photo", color = Color(0xFF7F8AA3), fontSize = 13.sp)
    }
}

@Composable
private fun Editor(vm: PhotoViewModel, onPick: () -> Unit, onShare: (List<Uri>) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val panelMax = maxHeight * 0.48f
        if (wide) {
            Row(Modifier.fillMaxSize().padding(12.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Viewer(vm, Modifier.weight(1f).fillMaxWidth())
                    Thumbs(vm)
                }
                Spacer(Modifier.width(12.dp))
                Controls(vm, onPick, onShare, Modifier.width(340.dp).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize().padding(8.dp)) {
                Viewer(vm, Modifier.weight(1f).fillMaxWidth())
                Thumbs(vm)
                Controls(vm, onPick, onShare, Modifier.fillMaxWidth().heightIn(max = panelMax))
            }
        }
    }
}

@Composable
private fun Thumbs(vm: PhotoViewModel) {
    if (vm.uris.size < 2) return
    LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(vm.uris) { i, u ->
            val t = vm.thumbs[u]
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(8.dp))
                    .border(2.dp, if (i == vm.index) Accent else Color.Transparent, RoundedCornerShape(8.dp))
                    .background(Panel).clickable { vm.select(i) }
            ) {
                if (t != null) Image(t.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun Viewer(vm: PhotoViewModel, modifier: Modifier) {
    val before = vm.original
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(Color(0x33000000)), contentAlignment = Alignment.Center) {
        var hold by remember { mutableStateOf(false) }
        if (before == null) CircularProgressIndicator()
        else Compare(before, vm.processed, hold)
        if (before != null) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(10.dp).clip(RoundedCornerShape(20.dp)).background(Color(0x99000000))
                    .pointerInput(Unit) { detectTapGestures(onPress = { hold = true; tryAwaitRelease(); hold = false }) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Visibility, null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp)); Text("Pred", color = Color.White, fontSize = 13.sp)
            }
        }
        if (vm.busy && before != null) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(20.dp)).background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp)); Text("Upravujem…", color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun Compare(before: Bitmap, after: Bitmap?, showBefore: Boolean) {
    var split by remember { mutableFloatStateOf(0.5f) }
    var scale by remember(before) { mutableFloatStateOf(1f) }
    var offset by remember(before) { mutableStateOf(Offset.Zero) }
    val b = remember(before) { before.asImageBitmap() }
    val a = remember(after) { after?.asImageBitmap() }
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier.fillMaxSize().clipToBounds()
            .pointerInput(before) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 10f)
                    offset = if (scale <= 1f) Offset.Zero else offset + pan
                }
            }
            .pointerInput(before) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 3f }) }
    ) {
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }
        Canvas(Modifier.fillMaxSize()) {
            val fit = min(size.width / b.width, size.height / b.height) * scale
            val dw = b.width * fit; val dh = b.height * fit
            val left = (size.width - dw) / 2 + offset.x
            val top = (size.height - dh) / 2 + offset.y
            val dstOff = IntOffset(left.roundToInt(), top.roundToInt())
            val dstSize = IntSize(dw.roundToInt(), dh.roundToInt())
            val fq = if (scale > 2f) FilterQuality.None else FilterQuality.Medium
            val sx = if (showBefore) size.width else size.width * split
            clipRect(right = sx) { drawImage(b, dstOffset = dstOff, dstSize = dstSize, filterQuality = fq) }
            clipRect(left = sx) { drawImage(a ?: b, dstOffset = dstOff, dstSize = dstSize, filterQuality = fq) }
            drawLine(Color.White, Offset(sx, 0f), Offset(sx, size.height), 2.dp.toPx())
        }
        Label("Pôvodná", Modifier.align(Alignment.TopStart))
        Label("Upravená", Modifier.align(Alignment.TopEnd).padding(top = 40.dp))
        val handle = 48.dp
        val hp = with(density) { handle.toPx() }
        Box(
            Modifier.offset { IntOffset((split * wPx - hp / 2).roundToInt(), (hPx / 2 - hp / 2).roundToInt()) }
                .size(handle).clip(CircleShape).background(Color.White)
                .pointerInput(Unit) {
                    detectDragGestures { ch, d -> ch.consume(); split = (split + d.x / wPx).coerceIn(0f, 1f) }
                },
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Default.CompareArrows, null, tint = Color.Black) }
    }
}

@Composable
private fun Label(t: String, m: Modifier) {
    Text(t, color = Color.White, fontSize = 12.sp, modifier = m.padding(10.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 4.dp))
}

@Composable
private fun Controls(vm: PhotoViewModel, onPick: () -> Unit, onShare: (List<Uri>) -> Unit, modifier: Modifier) {
    val s = vm.settings
    val a = s.adj
    fun set(f: (Adjust) -> Adjust) = vm.setAdjust(f(vm.settings.adj))
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Panel).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Fold Photo", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
            IconButton(onClick = onPick) { Icon(Icons.Default.PhotoLibrary, "Vybrať fotky", tint = Color.White) }
        }
        ReportCard(vm.report)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AutoFixHigh, null, tint = Accent); Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Automatická úprava", color = Color.White)
                Text("Opar, kontrast, farby a pleť", color = Color(0xFF8C96AD), fontSize = 12.sp)
            }
            Switch(s.autoTone, { vm.setAuto(it) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.save(false) }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Save, null); Spacer(Modifier.width(6.dp)); Text("Uložiť")
            }
            OutlinedButton(onClick = { vm.save(false) { onShare(it) } }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Share, null); Spacer(Modifier.width(6.dp)); Text("Zdieľať")
            }
        }
        if (vm.uris.size > 1) {
            FilledTonalButton(onClick = { vm.save(true) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.DoneAll, null); Spacer(Modifier.width(6.dp)); Text("Uložiť všetky (${vm.uris.size})")
            }
        }

        Section("Svetlo", Icons.Default.WbSunny, true) {
            Bipolar("Expozícia", a.exposure, 3f, ev = true) { v -> set { it.copy(exposure = v) } }
            Bipolar("Kontrast", a.contrast) { v -> set { it.copy(contrast = v) } }
            Bipolar("Svetlá", a.highlights) { v -> set { it.copy(highlights = v) } }
            Bipolar("Tiene", a.shadows) { v -> set { it.copy(shadows = v) } }
            Bipolar("Biele", a.whites) { v -> set { it.copy(whites = v) } }
            Bipolar("Čierne", a.blacks) { v -> set { it.copy(blacks = v) } }
        }
        Section("Farba", Icons.Default.Palette, true) {
            Bipolar("Teplota", a.temp, track = Brush.horizontalGradient(listOf(Color(0xFF5B8CFF), Color(0xFFFFC85B)))) { v -> set { it.copy(temp = v) } }
            Bipolar("Odtieň", a.tint, track = Brush.horizontalGradient(listOf(Color(0xFF5BD46B), Color(0xFFE05BD0)))) { v -> set { it.copy(tint = v) } }
            Bipolar("Živosť", a.vibrance) { v -> set { it.copy(vibrance = v) } }
            Bipolar("Sýtosť", a.saturation) { v -> set { it.copy(saturation = v) } }
        }
        Section("Efekty", Icons.Default.AutoAwesome, false) {
            Bipolar("Textúra", a.texture) { v -> set { it.copy(texture = v) } }
            Bipolar("Čistota", a.clarity) { v -> set { it.copy(clarity = v) } }
            Bipolar("Odstránenie oparu", a.dehaze) { v -> set { it.copy(dehaze = v) } }
        }
        Section("Detail", Icons.Default.Grain, false) {
            SliderRow("Zaostrenie", s.sharpen, 0f..1f) { vm.update(vm.settings.copy(sharpen = it)) }
            SliderRow("Redukcia šumu", s.noise, 0f..2f) { vm.update(vm.settings.copy(noise = it)) }
            SliderRow("Odstránenie rastra", s.screen, 0f..1f) { vm.update(vm.settings.copy(screen = it)) }
        }
        Row {
            TextButton(onClick = { vm.setAdjust(vm.autoAdj); if (!vm.settings.autoTone) vm.setAuto(true) }) {
                Icon(Icons.Default.AutoFixHigh, null); Spacer(Modifier.width(6.dp)); Text("Auto")
            }
            TextButton(onClick = { vm.setAuto(false) }) {
                Icon(Icons.Default.Restore, null); Spacer(Modifier.width(6.dp)); Text("Bez úprav")
            }
            TextButton(onClick = { vm.resetAll() }) { Text("Reset") }
        }
        Text(
            "Posuň bielu rukoväť alebo podrž „Pred“ pre porovnanie. Dvojklik / roztiahnutie = zoom. Dvojklik na názov posuvníka ho vynuluje.",
            color = Color(0xFF8C96AD), fontSize = 12.sp
        )
    }
}

@Composable
private fun Section(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, open: Boolean, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable(title) { mutableStateOf(open) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0x18000000))) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = Accent, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = Color(0xFFB8C2D8))
        }
        if (expanded) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), content = content)
    }
}

/** Posuvník so stredom v nule (ako v Lightroome). Mení sa naživo. */
@Composable
private fun Bipolar(label: String, value: Float, max: Float = 100f, ev: Boolean = false, track: Brush? = null, onChange: (Float) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f)
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onChange(0f) }) })
            val txt = if (ev) "%+.2f EV".format(value) else (if (value > 0.5f) "+" else "") + value.roundToInt()
            Text(txt, color = if (abs(value) > 0.005f) Accent else Color(0xFF8C96AD), fontSize = 13.sp)
        }
        Box(contentAlignment = Alignment.Center) {
            if (track != null) Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(track))
            Slider(
                value = value,
                onValueChange = { v -> onChange(if (ev) (v * 20).roundToInt() / 20f else v.roundToInt().toFloat()) },
                valueRange = -max..max,
                modifier = Modifier.height(32.dp),
                colors = if (track != null) SliderDefaults.colors(activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent) else SliderDefaults.colors(),
            )
        }
    }
}

@Composable
private fun ReportCard(r: Report?) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0x22000000)).padding(12.dp)) {
        if (r == null) { Text("Analyzujem fotku…", color = Color(0xFFB8C2D8)); return@Column }
        val level = when {
            r.sigmaY < 1.5f -> "nízky"
            r.sigmaY < 4f -> "stredný"
            else -> "vysoký"
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Grain, null, tint = Accent, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text("Šum: $level (σ ${"%.1f".format(r.sigmaY)})", color = Color.White)
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.GridOn, null, tint = Accent, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text(if (r.peaks > 0) "Raster: nájdený a odstránený (${r.peaks})" else "Raster: nenájdený", color = Color.White)
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row {
            Text(label, color = Color.White, modifier = Modifier.weight(1f))
            Text("${(v / range.endInclusive * 100).roundToInt()} %", color = Color(0xFFB8C2D8))
        }
        Slider(v, { v = it }, valueRange = range, onValueChangeFinished = { onChange(v) })
    }
}
