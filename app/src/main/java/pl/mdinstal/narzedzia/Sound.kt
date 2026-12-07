package pl.mdinstal.narzedzia

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

// ───────────────────────────── ANALIZA ─────────────────────────────

private const val FFT_SIZE = 4096
private const val BANDS = 31
private const val BAND_LOW = 20.0
private const val BAND_HIGH = 20000.0
private const val FLOOR_DB = -120.0

/** Poziomy w dB względem pełnej skali (dBFS); [bands] to pasma logarytmiczne 20 Hz – 20 kHz. */
class SoundFrame(val dbaFs: Double, val dbzFs: Double, val peakHz: Double, val bands: DoubleArray, val samplePeakDb: Double)

/** FFT radix-2 w miejscu; długość tablic musi być potęgą dwójki. */
private fun fft(re: DoubleArray, im: DoubleArray) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
        j = j or bit
        if (i < j) {
            re[i] = re[j].also { re[j] = re[i] }
            im[i] = im[j].also { im[j] = im[i] }
        }
    }
    var len = 2
    while (len <= n) {
        val ang = -2 * PI / len
        for (i in 0 until n step len) {
            for (k in 0 until len / 2) {
                val wr = cos(ang * k)
                val wi = sin(ang * k)
                val a = i + k
                val b = a + len / 2
                val tr = re[b] * wr - im[b] * wi
                val ti = re[b] * wi + im[b] * wr
                re[b] = re[a] - tr; im[b] = im[a] - ti
                re[a] += tr; im[a] += ti
            }
        }
        len = len shl 1
    }
}

/** Krzywa korekcyjna A (IEC 61672) jako mnożnik mocy. */
private fun aWeightPower(f: Double): Double {
    val f2 = f * f
    val ra = (12194.0 * 12194.0 * f2 * f2) /
        ((f2 + 20.6 * 20.6) * sqrt((f2 + 107.7 * 107.7) * (f2 + 737.9 * 737.9)) * (f2 + 12194.0 * 12194.0))
    return ra * ra * 10.0.pow(2.0 / 10)
}

private fun toDb(power: Double): Double = if (power <= 1e-12) FLOOR_DB else 10 * log10(power)

fun analyzeSound(x: FloatArray, rate: Int): SoundFrame {
    val n = x.size
    val mean = x.average()
    val re = DoubleArray(n)
    val im = DoubleArray(n)
    var windowPower = 0.0
    for (i in 0 until n) {
        val w = 0.5 - 0.5 * cos(2 * PI * i / n) // okno Hanna
        windowPower += w * w
        re[i] = (x[i] - mean) * w
    }
    fft(re, im)
    val bands = DoubleArray(BANDS)
    var a = 0.0
    var z = 0.0
    var peak = 0.0
    var peakBin = 0
    val ratio = log10(BAND_HIGH / BAND_LOW)
    for (k in 1 until n / 2) {
        val p = 2 * (re[k] * re[k] + im[k] * im[k]) / (n * windowPower)
        val f = k.toDouble() * rate / n
        z += p
        a += p * aWeightPower(f)
        if (p > peak) { peak = p; peakBin = k }
        if (f >= BAND_LOW && f < BAND_HIGH) {
            val b = (log10(f / BAND_LOW) / ratio * BANDS).toInt().coerceIn(0, BANDS - 1)
            bands[b] += p
        }
    }
    // Interpolacja paraboliczna daje dokładniejszą częstotliwość niż sam numer prążka.
    var bin = peakBin.toDouble()
    if (peakBin in 2 until n / 2 - 1) {
        fun m(k: Int) = toDb(re[k] * re[k] + im[k] * im[k])
        val l = m(peakBin - 1); val c = m(peakBin); val r = m(peakBin + 1)
        val d = l - 2 * c + r
        if (d != 0.0) bin += 0.5 * (l - r) / d
    }
    var top = 0f
    for (v in x) top = maxOf(top, kotlin.math.abs(v))
    return SoundFrame(toDb(a), toDb(z), bin * rate / n, DoubleArray(BANDS) { toDb(bands[it]) }, toDb(top.toDouble() * top))
}

// ───────────────────────────── EKRAN ─────────────────────────────

private const val PREFS = "sound_meter"
private const val KEY_OFFSET = "offset"
private const val LIMIT_DB = 85
private const val DEFAULT_OFFSET = 94 // przybliżenie: dBFS + offset = dB SPL; zależy od mikrofonu

/** Czyta mikrofon i oddaje kolejne ramki analizy, dopóki korutyna żyje. */
@SuppressLint("MissingPermission")
private suspend fun record(ctx: Context, onFrame: suspend (SoundFrame) -> Unit) = withContext(Dispatchers.IO) {
    val rate = 44100
    val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    check(min > 0) { "Mikrofon nie obsługuje 44,1 kHz" }
    // UNPROCESSED omija automatyczne wzmocnienie i redukcję szumów (jeśli telefon to potrafi).
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val raw = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    val source = if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    val rec = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FFT_SIZE * 4))
    try {
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "Nie można otworzyć mikrofonu" }
        rec.startRecording()
        val pcm = ShortArray(FFT_SIZE)
        while (isActive) {
            var got = 0
            while (got < FFT_SIZE && isActive) {
                val r = rec.read(pcm, got, FFT_SIZE - got)
                check(r > 0) { "Błąd odczytu mikrofonu ($r)" }
                got += r
            }
            if (got < FFT_SIZE) break
            val frame = analyzeSound(FloatArray(FFT_SIZE) { pcm[it] / 32768f }, rate)
            withContext(Dispatchers.Main) { onFrame(frame) }
        }
    } finally {
        rec.release()
    }
}

@Composable
fun SoundScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val prefs = remember { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var running by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        running = it
        denied = !it
    }

    // Mikrofon działa tylko, gdy ekran jest na wierzchu.
    val owner = LocalLifecycleOwner.current
    var visible by remember { mutableStateOf(true) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) visible = true
            if (e == Lifecycle.Event.ON_PAUSE) visible = false
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    var offset by remember { mutableIntStateOf(prefs.getInt(KEY_OFFSET, DEFAULT_OFFSET)) }
    var weightA by remember { mutableStateOf(true) }
    var frame by remember { mutableStateOf<SoundFrame?>(null) }
    var level by remember { mutableDoubleStateOf(FLOOR_DB) }
    var minDb by remember { mutableDoubleStateOf(Double.MAX_VALUE) }
    var maxDb by remember { mutableDoubleStateOf(-Double.MAX_VALUE) }
    var peakDb by remember { mutableDoubleStateOf(-Double.MAX_VALUE) }
    var energy by remember { mutableDoubleStateOf(0.0) }
    var count by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val log = remember { SoundLog() }

    fun reset() {
        minDb = Double.MAX_VALUE; maxDb = -Double.MAX_VALUE; peakDb = -Double.MAX_VALUE
        energy = 0.0; count = 0; frame = null
        log.clear()
    }

    LaunchedEffect(running, visible, weightA) {
        if (!running || !visible) return@LaunchedEffect
        error = null
        try {
            record(ctx) { f ->
                frame = f
                val db = if (weightA) f.dbaFs else f.dbzFs
                // Stała czasowa podobna do trybu FAST (ok. 125 ms), żeby cyfry nie skakały.
                level = if (count == 0) db else level + 0.5 * (db - level)
                minDb = minOf(minDb, db)
                maxDb = maxOf(maxDb, db)
                peakDb = maxOf(peakDb, f.samplePeakDb)
                energy += 10.0.pow(db / 10)
                log.add(db, f.bands)
                count++
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Błąd mikrofonu"
            running = false
        }
    }

    fun show(v: Double) = if (count == 0) "–" else (v + offset).roundToInt().toString()
    val leq = if (count == 0) 0.0 else 10 * log10(energy / count)
    val unit = if (weightA) "dBA" else "dBZ"

    fun export(pdf: Boolean) {
        if (count == 0) return
        // Migawka w chwili dotknięcia: pomiar trwa dalej, a plik ma stałe wartości.
        val report = log.report(offset, weightA, minDb + offset, leq + offset, maxDb + offset, peakDb + offset)
        try {
            if (pdf) PdfUtil.share(ctx, SoundExport.pdf(ctx, report))
            else PdfUtil.share(ctx, SoundExport.csv(ctx, report), "text/csv", "Udostępnij CSV")
        } catch (e: Exception) {
            error = "Eksport nieudany: ${e.message}"
        }
    }

    fun setOffset(v: Int) {
        offset = v
        prefs.edit().putInt(KEY_OFFSET, v).apply()
    }

    AppScaffold("Sonometr", onBack) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (denied) SubText("Brak dostępu do mikrofonu. Włącz uprawnienie w ustawieniach aplikacji w telefonie.")
                error?.let { Text(it, color = cs.error) }

                val now = level + offset
                AppCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(show(level), fontSize = 80.sp, fontWeight = FontWeight.Bold, color = cs.onSurface)
                            Text(unit, Modifier.padding(start = 8.dp, bottom = 16.dp), fontSize = 24.sp, color = cs.onSurfaceVariant)
                        }
                        Text(
                            when {
                                count == 0 -> if (running) "Mierzę…" else "Naciśnij Start, aby rozpocząć"
                                now < 30 -> "Cisza"
                                now < 55 -> "Cicho"
                                now < 70 -> "Umiarkowanie"
                                now < LIMIT_DB -> "Głośno"
                                else -> "Niebezpiecznie"
                            },
                            Modifier.clip(RoundedCornerShape(20.dp)).background(cs.primary.copy(alpha = 0.12f))
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            color = cs.primary, fontWeight = FontWeight.Medium
                        )
                    }
                }

                LoudnessScale(if (count == 0) null else now)

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile("MIN", show(minDb), Color(0xFF2E9E4F), Modifier.weight(1f))
                    StatTile("ŚREDNIA (LEQ)", show(leq), Color(0xFF3D7BD9), Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile("MAX", show(maxDb), Color(0xFFD04A3A), Modifier.weight(1f))
                    StatTile("SZCZYT", show(peakDb), Color(0xFFD9822B), Modifier.weight(1f))
                }

                AppCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Ostatnie 60 s", fontWeight = FontWeight.Bold, color = cs.onSurface)
                        val recent = remember(count) { log.recent(120).map { it + offset } }
                        History(recent)
                    }
                }

                AppCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Spektrum", fontWeight = FontWeight.Bold, color = cs.onSurface)
                        SubText("Dominanta: " + (frame?.takeIf { it.dbzFs > -90 }?.let { "${it.peakHz.roundToInt()} Hz" } ?: "–"))
                        Spectrum(frame, offset)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { export(true) }, enabled = count > 0, modifier = Modifier.weight(1f)) { Text("Raport PDF") }
                    OutlinedButton(onClick = { export(false) }, enabled = count > 0, modifier = Modifier.weight(1f)) { Text("Dane CSV") }
                }
                OutlinedButton(onClick = { weightA = !weightA; reset() }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (weightA) "Korekcja A (dotknij, by wyłączyć)" else "Bez korekcji (dotknij, by włączyć A)")
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Kalibracja: ${offset - DEFAULT_OFFSET} dB", Modifier.weight(1f), color = cs.onSurface)
                    OutlinedButton(onClick = { setOffset(offset - 1) }) { Text("−1") }
                    OutlinedButton(onClick = { setOffset(offset + 1) }) { Text("+1") }
                }
                SubText("Pomiar orientacyjny: mikrofon telefonu nie jest przyrządem wzorcowanym. Dźwięk nie jest nagrywany ani wysyłany.")
            }

            // Przyciski stale widoczne na dole ekranu.
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        if (running) running = false
                        else if (granted) running = true
                        else ask.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text(if (running) "Stop" else "Start", fontSize = 16.sp) }
                OutlinedButton(onClick = { reset() }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Reset", fontSize = 16.sp) }
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, color: Color, modifier: Modifier) {
    AppCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$value dB", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

/** Skala z równo rozstawionymi progami 0 / 40 / 70 / 85 / 120 dB. */
@Composable
private fun LoudnessScale(db: Double?) {
    val marks = listOf(0, 40, 70, LIMIT_DB, 120)
    val names = listOf("Cisza", "Cicho", "Umiark.", "Głośno", "Groźnie")
    val position = db?.let { v ->
        val c = v.coerceIn(0.0, 120.0)
        val i = (1 until marks.size).first { c <= marks[it] }
        ((i - 1 + (c - marks[i - 1]) / (marks[i] - marks[i - 1])) / (marks.size - 1)).toFloat()
    } ?: 0f
    AppCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                marks.forEach { SubText("$it") }
            }
            LinearProgressIndicator(
                progress = { position },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).height(10.dp)
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                names.forEach { SubText(it) }
            }
        }
    }
}

/** Wykres poziomu z ostatnich 60 s (punkt co ok. 0,5 s), najnowszy po prawej. */
@Composable
private fun History(values: List<Double>) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    val txt = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(180.dp).padding(top = 8.dp)) {
        val left = 28.dp.toPx()
        val bottom = size.height - 18.dp.toPx()
        val top = 6.dp.toPx()
        fun y(db: Double) = bottom - (db / 120).toFloat().coerceIn(0f, 1f) * (bottom - top)
        val paint = android.graphics.Paint().apply {
            color = txt.toArgb(); textSize = 10.sp.toPx(); isAntiAlias = true
        }
        val nc = drawContext.canvas.nativeCanvas
        paint.textAlign = android.graphics.Paint.Align.RIGHT
        for (db in 20..120 step 20) {
            drawLine(grid, Offset(left, y(db.toDouble())), Offset(size.width, y(db.toDouble())), 1f)
            nc.drawText("$db", left - 4.dp.toPx(), y(db.toDouble()) + 3.dp.toPx(), paint)
        }
        val limit = y(LIMIT_DB.toDouble())
        drawLine(
            Color(0xFFD04A3A), Offset(left, limit), Offset(size.width, limit), 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
        )
        paint.textAlign = android.graphics.Paint.Align.LEFT
        nc.drawText("-60 s", left, size.height - 4.dp.toPx(), paint)
        paint.textAlign = android.graphics.Paint.Align.RIGHT
        nc.drawText("teraz", size.width, size.height - 4.dp.toPx(), paint)
        val step = (size.width - left) / 119
        val start = size.width - (values.size - 1) * step
        for (i in 1 until values.size) {
            drawLine(line, Offset(start + (i - 1) * step, y(values[i - 1])), Offset(start + i * step, y(values[i])), 2.dp.toPx())
        }
    }
}

@Composable
private fun Spectrum(frame: SoundFrame?, offset: Int) {
    val bar = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    val txt = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(200.dp).padding(top = 8.dp)) {
        val left = 28.dp.toPx()
        val bottom = size.height - 18.dp.toPx()
        val width = size.width - left
        val paint = android.graphics.Paint().apply {
            color = txt.toArgb(); textSize = 10.sp.toPx(); isAntiAlias = true
        }
        val nc = drawContext.canvas.nativeCanvas
        // Skala pionowa 0–100 dB
        paint.textAlign = android.graphics.Paint.Align.RIGHT
        for (db in 0..100 step 20) {
            val y = bottom - db / 100f * (bottom - 6.dp.toPx())
            drawLine(grid, Offset(left, y), Offset(size.width, y), 1f)
            nc.drawText("$db", left - 4.dp.toPx(), y + 3.dp.toPx(), paint)
        }
        paint.textAlign = android.graphics.Paint.Align.CENTER
        listOf(31.5 to "31", 125.0 to "125", 500.0 to "500", 2000.0 to "2k", 8000.0 to "8k").forEach { (f, label) ->
            val x = left + (log10(f / BAND_LOW) / log10(BAND_HIGH / BAND_LOW)).toFloat() * width
            nc.drawText(label, x, size.height - 4.dp.toPx(), paint)
        }
        val bands = frame?.bands ?: return@Canvas
        val w = width / bands.size
        bands.forEachIndexed { i, v ->
            val h = ((v + offset) / 100).toFloat().coerceIn(0f, 1f) * (bottom - 6.dp.toPx())
            drawRect(bar, Offset(left + i * w + 1f, bottom - h), Size(w - 2f, h))
        }
    }
}
