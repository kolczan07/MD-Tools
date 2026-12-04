package pl.mdinstal.narzedzia

import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Więcej kamer naraz to zbyt dużo procesów ping jak na telefon. */
private const val MAX_CAMS = 16

private data class CamResult(val text: String, val lost: Boolean)

private fun describe(s: PingStats): CamResult {
    val loss = String.format(Locale("pl", "PL"), "%.1f", s.lossPercent)
    val times = if (s.received == 0) "brak odpowiedzi" else "śr. ${ms(s.avg)}, maks. ${ms(s.max)}"
    return CamResult("Straty $loss% (${s.lost}/${s.sent}), seria ${s.longestStreak}\n$times", s.lost > 0)
}

/** Test łączności kilku kamer jednocześnie: każda dostaje własną serię pingów. Niczego w kamerach nie zmienia. */
@Composable
fun CamTestScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    // adres IP → opis (model z SADP albo „dodany ręcznie”)
    val cams = remember { mutableStateMapOf<String, String>() }
    val selected = remember { mutableStateListOf<String>() }
    val results = remember { mutableStateMapOf<String, CamResult>() }
    var manual by remember { mutableStateOf("") }
    var size by remember { mutableIntStateOf(1400) }
    var interval by remember { mutableIntStateOf(500) }
    var job by remember { mutableStateOf<Job?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val running = job != null

    var streamIp by remember { mutableStateOf<String?>(null) }

    fun scan() {
        if (scanning) return
        scanning = true
        scope.launch {
            try {
                sadpScan(ctx) { d -> if (d.ip.isNotBlank()) cams[d.ip] = d.model }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Nie udało się wyszukać kamer: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                scanning = false
            }
        }
    }

    LaunchedEffect(Unit) { scan() }

    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    fun addManual() {
        val ip = manual.trim()
        if (!Regex("(\\d{1,3}\\.){3}\\d{1,3}").matches(ip) || ip.split('.').any { it.toInt() > 255 }) {
            error = "Wpisz poprawny adres IP."
            return
        }
        error = ""
        if (ip !in cams) cams[ip] = "dodany ręcznie"
        if (ip !in selected && selected.size < MAX_CAMS) selected.add(ip)
        manual = ""
    }

    fun start() {
        val targets = selected.toList()
        if (targets.isEmpty()) {
            error = "Zaznacz przynajmniej jedną kamerę."
            return
        }
        error = ""
        results.clear()
        val bytes = size
        val every = interval.toLong()
        job = scope.launch {
            try {
                coroutineScope {
                    targets.forEach { ip ->
                        launch {
                            val stats = PingStats()
                            while (true) {
                                ensureActive()
                                val started = SystemClock.elapsedRealtime()
                                stats.add(withContext(Dispatchers.IO) { pingOnce(ip, bytes) })
                                results[ip] = describe(stats)
                                delay(maxOf(0L, every - (SystemClock.elapsedRealtime() - started)))
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Błąd testu: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                job = null
            }
        }
    }

    streamIp?.let { ip ->
        BackHandler { streamIp = null }
        StreamTestScreen(ip, cams[ip].orEmpty(), onBack = { streamIp = null })
        return
    }

    AppScaffold("Test kamer", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(56, 1400).forEach { s ->
                    FilterChip(selected = size == s, enabled = !running, onClick = { size = s }, label = { Text(if (s == 56) "64 B" else "1400 B") })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(200 to "co 0,2 s", 500 to "co 0,5 s", 1000 to "co 1 s").forEach { (v, label) ->
                    FilterChip(selected = interval == v, enabled = !running, onClick = { interval = v }, label = { Text(label) })
                }
            }
            Button(onClick = { val j = job; if (j != null) j.cancel() else start() }, modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "Stop" else "Start (${selected.size})")
            }
            if (error.isNotEmpty()) Text(error, fontSize = 13.sp, color = cs.error)
            if (!running) {
                LabeledField("Dodaj IP ręcznie:", manual, { manual = it })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { addManual() }) { Text("Dodaj") }
                    OutlinedButton(enabled = !scanning, onClick = { scan() }) { Text(if (scanning) "Szukam…" else "Szukaj kamer") }
                    if (results.isNotEmpty()) OutlinedButton(onClick = {
                        val report = "Test kamer, pakiet ${if (size == 56) 64 else size} B, co $interval ms\n\n" +
                            results.entries.sortedBy { it.key }.joinToString("\n\n") { "${it.key} (${cams[it.key].orEmpty()})\n${it.value.text}" }
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                        ctx.startActivity(Intent.createChooser(send, "Udostępnij raport"))
                    }) { Text("Raport") }
                }
            }
            SubText("Dotyczy łącza telefon–kamera: przy telefonie na Wi-Fi straty mogą pochodzić z samego Wi-Fi.")
            val ordered = cams.keys.sortedBy { ip -> ip.split('.').joinToString("") { it.padStart(3, '0') } }
            ordered.forEach { ip ->
                val r = results[ip]
                AppCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = ip in selected, enabled = !running,
                            onCheckedChange = { on ->
                                if (!on) selected.remove(ip) else if (selected.size < MAX_CAMS) selected.add(ip) else error = "Najwyżej $MAX_CAMS kamer naraz."
                            }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(ip, fontWeight = FontWeight.Bold, color = cs.onSurface)
                            SubText(cams[ip].orEmpty())
                            if (r != null) Text(r.text, fontSize = 13.sp, color = if (r.lost) cs.error else cs.onSurface)
                            if (!running) TextButton(onClick = { streamIp = ip }) { Text("Test obrazu (RTSP)") }
                        }
                    }
                }
            }
        }
    }
}
