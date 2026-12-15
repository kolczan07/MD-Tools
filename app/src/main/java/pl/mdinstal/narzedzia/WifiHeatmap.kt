@file:OptIn(ExperimentalMaterial3Api::class)

package pl.mdinstal.narzedzia

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

// ───────────────────────────── MODEL ─────────────────────────────

/** Jeden nadajnik widziany w punkcie pomiarowym. */
private data class HmAp(val bssid: String, val ssid: String, val level: Int, val freq: Int)

/** Punkt pomiarowy: położenie na rzucie (0..1) i wszystkie nadajniki widziane w tym miejscu. */
private data class HmSample(val x: Float, val y: Float, val aps: List<HmAp>)

private const val HM_FLOOR = -100
private const val HM_BEST = -45
private const val HM_WORST = -90

private fun hmBand(freq: Int): String = when {
    freq < 3000 -> "2,4"
    freq >= 5925 -> "6"
    else -> "5"
}

/** Wartość (dBm) do mapy dla wybranej sieci / nadajnika; brak sygnału = HM_FLOOR. */
private fun hmValue(s: HmSample, ssid: String?, bssid: String?): Int {
    var best = HM_FLOOR
    for (a in s.aps) {
        if (ssid != null && a.ssid != ssid) continue
        if (bssid != null && a.bssid != bssid) continue
        if (a.level > best) best = a.level
    }
    return best
}

private fun hmColor(level: Int, alpha: Int): Int {
    val t = ((level - HM_WORST).toFloat() / (HM_BEST - HM_WORST)).coerceIn(0f, 1f)
    return android.graphics.Color.HSVToColor(alpha.coerceIn(0, 255), floatArrayOf(t * 120f, 0.9f, 0.95f))
}

/** Interpolacja IDW na siatce; przezroczystość maleje z odległością od najbliższego pomiaru. */
private fun buildHeat(samples: List<HmSample>, ssid: String?, bssid: String?, aspect: Float): Bitmap? {
    if (samples.isEmpty()) return null
    val w = 64
    val h = max(8, (w / aspect).toInt())
    val xs = FloatArray(samples.size) { samples[it].x }
    val ys = FloatArray(samples.size) { samples[it].y }
    val vs = FloatArray(samples.size) { hmValue(samples[it], ssid, bssid).toFloat() }
    val pix = IntArray(w * h)
    val ar = aspect
    for (j in 0 until h) {
        for (i in 0 until w) {
            val px = (i + 0.5f) / w
            val py = (j + 0.5f) / h
            var sw = 0f
            var sv = 0f
            var dmin = Float.MAX_VALUE
            for (k in xs.indices) {
                val dx = (px - xs[k]) * ar // odległość w jednostkach wysokości rzutu
                val dy = py - ys[k]
                val d2 = dx * dx + dy * dy
                val wt = 1f / (d2 + 0.0004f)
                sw += wt
                sv += wt * vs[k]
                if (d2 < dmin) dmin = d2
            }
            val v = sv / sw
            val d = sqrt(dmin)
            val a = (1f - (d - 0.12f) / 0.30f).coerceIn(0f, 1f)
            pix[j * w + i] = hmColor(v.toInt(), (a * 165f).toInt())
        }
    }
    return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
}

// ───────────────────────────── ZAPIS ─────────────────────────────

private fun hmFile(c: Context) = File(c.filesDir, "wifi_heatmap.json")
private fun hmPlanFile(c: Context) = File(c.filesDir, "wifi_plan.jpg")

private fun hmSave(c: Context, list: List<HmSample>) {
    try {
        val arr = JSONArray()
        for (s in list) {
            val o = JSONObject().put("x", s.x.toDouble()).put("y", s.y.toDouble())
            val aps = JSONArray()
            for (a in s.aps) {
                aps.put(JSONObject().put("b", a.bssid).put("s", a.ssid).put("l", a.level).put("f", a.freq))
            }
            o.put("aps", aps)
            arr.put(o)
        }
        hmFile(c).writeText(arr.toString())
    } catch (e: Exception) { }
}

private fun hmLoad(c: Context): List<HmSample> = try {
    val f = hmFile(c)
    if (!f.exists()) emptyList() else {
        val arr = JSONArray(f.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val aps = o.getJSONArray("aps")
            HmSample(
                o.getDouble("x").toFloat(), o.getDouble("y").toFloat(),
                (0 until aps.length()).map { k ->
                    val a = aps.getJSONObject(k)
                    HmAp(a.getString("b"), a.getString("s"), a.getInt("l"), a.getInt("f"))
                }
            )
        }
    }
} catch (e: Exception) {
    emptyList()
}

private fun hmLoadPlan(c: Context): Bitmap? = try {
    val f = hmPlanFile(c)
    if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
} catch (e: Exception) {
    null
}

/** Wczytuje zdjęcie/plan z galerii, zmniejsza do ~1600 px i zapisuje w pamięci aplikacji. */
private fun hmImportPlan(c: Context, uri: android.net.Uri): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    if (bmp != null) {
        hmPlanFile(c).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    }
    bmp
} catch (e: Exception) {
    null
}

// ───────────────────────────── EKRAN ─────────────────────────────

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
private fun hmRead(wm: WifiManager): List<HmAp> = try {
    wm.scanResults.map { HmAp(it.BSSID ?: "", it.SSID.ifEmpty { "(ukryta sieć)" }, it.level, it.frequency) }
        .filter { it.bssid.isNotEmpty() }
} catch (e: Exception) {
    emptyList()
}

@Composable
fun WifiHeatmapScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val wm = remember { ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION) }

    val samples = remember { mutableStateListOf<HmSample>().apply { addAll(hmLoad(ctx)) } }
    var plan by remember { mutableStateOf(hmLoadPlan(ctx)) }
    val planPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val bmp = withContext(Dispatchers.IO) { hmImportPlan(ctx, uri) }
            if (bmp != null) {
                // Stary rząd punktów nie pasuje do nowego rzutu.
                if (plan != null && samples.isNotEmpty()) { samples.clear(); hmSave(ctx, samples) }
                plan = bmp
            }
        }
    }

    var live by remember { mutableStateOf<List<HmAp>>(emptyList()) }
    var scanTick by remember { mutableIntStateOf(0) }
    if (granted) {
        DisposableEffect(Unit) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) { live = hmRead(wm); scanTick++ }
            }
            ContextCompat.registerReceiver(
                ctx, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED
            )
            live = hmRead(wm)
            onDispose { try { ctx.unregisterReceiver(receiver) } catch (e: Exception) { } }
        }
    }

    var selSsid by remember { mutableStateOf<String?>(null) }
    var selBssid by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    // Wybór sieci: znane SSID z pomiarów i z bieżącego skanu.
    val allAps = remember(samples.size, live) { samples.flatMap { it.aps } + live }
    val ssids = remember(allAps) { allAps.map { it.ssid }.distinct().sortedBy { it.lowercase() } }
    val bssidsOfSel = remember(allAps, selSsid) {
        if (selSsid == null) emptyList()
        else allAps.filter { it.ssid == selSsid }.map { it.bssid to it.freq }.distinctBy { it.first }.sortedBy { it.first }
    }
    val allNets = "Wszystkie sieci"
    val allAp = "Wszystkie AP"
    fun apLabel(b: String, f: Int) = "…${b.takeLast(8)} (${hmBand(f)} GHz)"

    val aspect = plan?.let { it.width.toFloat() / it.height } ?: 1.33f
    val heat = remember(samples.size, selSsid, selBssid, aspect) {
        buildHeat(samples.toList(), selSsid, selBssid, aspect)
    }

    fun measureAt(nx: Float, ny: Float) {
        if (busy) return
        scope.launch {
            busy = true
            val t0 = scanTick
            try { @Suppress("DEPRECATION") wm.startScan() } catch (e: Exception) { }
            // Android ogranicza częstość skanów — przy braku świeżego wyniku bierzemy ostatni znany.
            withTimeoutOrNull(4500) { snapshotFlow { scanTick }.first { it != t0 } }
            val aps = hmRead(wm)
            if (aps.isNotEmpty()) {
                samples.add(HmSample(nx, ny, aps))
                hmSave(ctx, samples)
            }
            busy = false
        }
    }

    AppScaffold("Heatmapa WiFi", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!granted) {
                SubText("Heatmapa potrzebuje uprawnienia do lokalizacji (wymóg Androida dla skanowania Wi-Fi).")
                Button(onClick = { permLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION) }) { Text("Nadaj uprawnienie") }
                return@Column
            }

            SubText("Sieć na mapie")
            val netOpts = listOf(allNets) + ssids
            ChipRow(
                options = netOpts,
                selected = setOf(selSsid ?: allNets),
                onToggle = { o -> selSsid = if (o == allNets) null else o; selBssid = null }
            )
            if (selSsid != null && bssidsOfSel.size > 1) {
                val apOpts = listOf(allAp) + bssidsOfSel.map { apLabel(it.first, it.second) }
                val cur = selBssid?.let { b -> bssidsOfSel.firstOrNull { it.first == b }?.let { apLabel(it.first, it.second) } } ?: allAp
                ChipRow(
                    options = apOpts,
                    selected = setOf(cur),
                    onToggle = { o ->
                        val i = apOpts.indexOf(o)
                        selBssid = if (i <= 0) null else bssidsOfSel[i - 1].first
                    }
                )
            }

            AppCard(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.fillMaxWidth().padding(8.dp).aspectRatio(aspect).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .onSizeChanged { canvasSize = it }
                        .pointerInput(samples.size) {
                            detectTapGestures(
                                onTap = { o -> measureAt((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f)) },
                                onLongPress = { o ->
                                    // Długie przytrzymanie usuwa najbliższy punkt pomiarowy.
                                    val nx = o.x / size.width
                                    val ny = o.y / size.height
                                    var bi = -1
                                    var bd = Float.MAX_VALUE
                                    samples.forEachIndexed { i, s ->
                                        val dx = (s.x - nx) * aspect
                                        val dy = s.y - ny
                                        val d = dx * dx + dy * dy
                                        if (d < bd) { bd = d; bi = i }
                                    }
                                    if (bi >= 0 && sqrt(bd) < 0.08f) { samples.removeAt(bi); hmSave(ctx, samples) }
                                }
                            )
                        }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val p = plan
                        if (p != null) {
                            drawImage(
                                p.asImageBitmap(), dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                                filterQuality = FilterQuality.Medium
                            )
                        } else {
                            // Bez rzutu: siatka co 10% jako punkt odniesienia.
                            for (i in 1..9) {
                                val gx = size.width * i / 10f
                                val gy = size.height * i / 10f
                                drawLine(Color.Gray.copy(alpha = 0.25f), Offset(gx, 0f), Offset(gx, size.height))
                                drawLine(Color.Gray.copy(alpha = 0.25f), Offset(0f, gy), Offset(size.width, gy))
                            }
                        }
                        val h = heat
                        if (h != null) {
                            drawImage(
                                h.asImageBitmap(), srcOffset = IntOffset.Zero, srcSize = IntSize(h.width, h.height),
                                dstOffset = IntOffset.Zero, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                                filterQuality = FilterQuality.High
                            )
                        }
                        val paint = android.graphics.Paint().apply {
                            isAntiAlias = true
                            textSize = 11.sp.toPx()
                            textAlign = android.graphics.Paint.Align.CENTER
                            color = android.graphics.Color.BLACK
                            setShadowLayer(3f, 0f, 0f, android.graphics.Color.WHITE)
                        }
                        for (s in samples) {
                            val c = Offset(s.x * size.width, s.y * size.height)
                            val v = hmValue(s, selSsid, selBssid)
                            drawCircle(Color.White, 6.dp.toPx(), c)
                            drawCircle(Color.Black, 6.dp.toPx(), c, style = Stroke(1.5f.dp.toPx()))
                            drawContext.canvas.nativeCanvas.drawText(
                                if (v <= HM_FLOOR) "–" else "$v", c.x, c.y - 10.dp.toPx(), paint
                            )
                        }
                    }
                    if (busy) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                            Text("Pomiar…", color = Color.White, fontSize = 16.sp)
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(hmColor(HM_WORST, 255)), Color(hmColor((HM_WORST + HM_BEST) / 2, 255)), Color(hmColor(HM_BEST, 255)))
                            )
                        )
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SubText("$HM_WORST dBm (słabo)")
                    SubText("$HM_BEST dBm (świetnie)")
                }
            }

            val vals = samples.map { hmValue(it, selSsid, selBssid) }.filter { it > HM_FLOOR }
            SubText(
                if (samples.isEmpty()) {
                    (if (plan == null) "Wgraj rzut (opcjonalnie), potem " else "") +
                        "stań w pomieszczeniu i stuknij na mapie swoje miejsce — aplikacja zmierzy wszystkie sieci. " +
                        "Długie przytrzymanie usuwa punkt."
                } else if (vals.isEmpty()) {
                    "Punkty: ${samples.size}. Wybrana sieć nie była widoczna w żadnym z nich."
                } else {
                    "Punkty: ${samples.size}  •  min ${vals.min()}  śr ${vals.average().toInt()}  max ${vals.max()} dBm"
                }
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { planPicker.launch("image/*") }) {
                    Text(if (plan == null) "Wgraj rzut" else "Zmień rzut")
                }
                OutlinedButton(
                    enabled = samples.isNotEmpty(),
                    onClick = { samples.removeAt(samples.lastIndex); hmSave(ctx, samples) }
                ) { Text("Cofnij") }
                OutlinedButton(
                    enabled = samples.isNotEmpty() || plan != null,
                    onClick = {
                        if (!confirmClear) confirmClear = true
                        else {
                            samples.clear(); hmSave(ctx, samples)
                            plan = null; hmPlanFile(ctx).delete()
                            confirmClear = false
                        }
                    }
                ) { Text(if (confirmClear) "Na pewno?" else "Wyczyść") }
            }
        }
    }
}
