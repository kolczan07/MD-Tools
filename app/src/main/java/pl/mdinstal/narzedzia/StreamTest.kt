package pl.mdinstal.narzedzia

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Test strumienia RTSP jednej kamery: podgląd z licznikami LibVLC oraz osobny pomiar strat pakietów RTP po UDP.
 * Jedna próba logowania na każde „Start” — po błędzie nie ponawiamy, żeby nie zablokować kamery.
 */
@Composable
fun StreamTestScreen(ip: String, model: String, onBack: () -> Unit, fixedUrl: String? = null) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    var creds by remember { mutableStateOf(Prefs.camCredsFor(ctx, ip)) }
    var login by remember { mutableStateOf<CamLogin?>(null) }
    var asking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // co zrobić po wpisaniu hasła: true = pomiar strat, false = podgląd
    var wantLoss by remember { mutableStateOf(false) }
    val maxCh = remember { nvrChannels(model) }
    var channel by remember { mutableIntStateOf(1) }
    var main by remember { mutableStateOf(true) }
    var udp by remember { mutableStateOf(false) }
    var measuring by remember { mutableStateOf(false) }
    var lossReport by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    val vlc = remember { LibVLC(ctx.applicationContext, arrayListOf("--network-caching=300")) }
    val player = remember { MediaPlayer(vlc) }
    var media by remember { mutableStateOf<Media?>(null) }

    DisposableEffect(Unit) {
        player.setEventListener { e ->
            if (e.type == MediaPlayer.Event.EncounteredError) {
                error = "Nie udało się odtworzyć strumienia (login, hasło, kodek albo transport). Nie ponawiam automatycznie."
                running = false
                wantLoss = false
                failed = true
                asking = true
            } else if (e.type == MediaPlayer.Event.Playing) {
                login?.save(ctx, ip)
                login = null
            } else if (e.type == MediaPlayer.Event.EndReached) {
                error = "Kamera zakończyła strumień."
                running = false
            }
        }
        onDispose {
            player.setEventListener(null)
            try { player.stop() } catch (e: Exception) { }
            try { player.detachViews() } catch (e: Exception) { }
            player.release()
            media?.release()
            vlc.release()
        }
    }

    DisposableEffect(running, measuring) {
        view.keepScreenOn = running || measuring
        onDispose { view.keepScreenOn = false }
    }

    fun streamUrl() = fixedUrl ?: ("rtsp://$ip:554/Streaming/Channels/$channel" + (if (main) "01" else "02"))

    fun start() {
        val c = creds ?: return
        error = ""
        report = ""
        lossReport = ""
        player.stop()
        media?.release()
        val m = Media(vlc, Uri.parse(streamUrl()))
        m.addOption(":rtsp-user=${c.first}")
        m.addOption(":rtsp-pwd=${c.second}")
        if (!udp) m.addOption(":rtsp-tcp")
        m.addOption(":network-caching=300")
        m.setHWDecoderEnabled(true, false)
        player.media = m
        media = m
        player.play()
        running = true
    }

    // Odczyt liczników co sekundę.
    LaunchedEffect(running) {
        if (!running) {
            player.stop()
            return@LaunchedEffect
        }
        val begin = SystemClock.elapsedRealtime()
        var lastAt = begin
        var lastBytes = 0L
        var totalBytes = 0L
        var stalls = 0
        var lastShown = 0
        var firstShown = 0
        var firstAt = 0L
        while (true) {
            delay(1000)
            val s = media?.stats ?: continue
            val now = SystemClock.elapsedRealtime()
            val bytes = s.demuxReadBytes.toLong()
            val delta = maxOf(0L, bytes - lastBytes)
            if (delta == 0L && totalBytes > 0) stalls++
            totalBytes += delta
            val mbit = delta * 8.0 / maxOf(1L, now - lastAt) / 1000.0
            val avg = totalBytes * 8.0 / maxOf(1L, now - begin) / 1000.0
            val shown = s.displayedPictures
            val fps = maxOf(0, shown - lastShown) * 1000.0 / maxOf(1L, now - lastAt)
            // średnia od pierwszego obrazu, żeby czas łączenia jej nie zaniżał
            if (firstAt == 0L && shown > 0) { firstAt = now; firstShown = shown }
            val avgFps = if (firstAt == 0L || now == firstAt) 0.0 else (shown - firstShown) * 1000.0 / (now - firstAt)
            lastShown = shown
            lastBytes = bytes
            lastAt = now
            val pl = Locale("pl", "PL")
            report = "Czas: ${(now - begin) / 1000} s\n" +
                "Przepływność: " + String.format(pl, "%.2f", mbit) + " Mbit/s (śr. " + String.format(pl, "%.2f", avg) + ")\n" +
                "Wyświetlane FPS: " + String.format(pl, "%.1f", fps) + " (śr. " + String.format(pl, "%.1f", avgFps) + ")\n" +
                "Klatki wyświetlone: $shown\n" +
                "Klatki zgubione: ${s.lostPictures}\n" +
                "Uszkodzone pakiety: ${s.demuxCorrupted}   Nieciągłości: ${s.demuxDiscontinuity}\n" +
                "Sekundy bez danych: $stalls" +
                if (totalBytes == 0L && now - begin > 8000) "\nBrak danych — przy UDP spróbuj TCP." else ""
        }
    }

    LaunchedEffect(measuring) {
        val c = creds
        if (!measuring || c == null) return@LaunchedEffect
        try {
            measureRtpLoss(streamUrl(), c.first, c.second) {
                // pierwszy raport oznacza, że kamera przyjęła logowanie
                login?.save(ctx, ip)
                login = null
                lossReport = it
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Pomiar nie powiódł się."
            measuring = false
            if (error.contains("odrzuciła")) { wantLoss = true; failed = true; asking = true }
        }
    }

    AppScaffold("Test obrazu", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("$ip  $model", fontWeight = FontWeight.Bold, color = cs.onBackground)
            AndroidView(
                factory = { VLCVideoLayout(it).also { v -> player.attachViews(v, null, false, false) } },
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (fixedUrl == null) {
                FilterChip(selected = main, enabled = !running && !measuring, onClick = { main = true }, label = { Text("Główny") })
                FilterChip(selected = !main, enabled = !running && !measuring, onClick = { main = false }, label = { Text("Pomocniczy") })
                }
                FilterChip(selected = udp, enabled = !running && !measuring, onClick = { udp = true }, label = { Text("UDP") })
                FilterChip(selected = !udp, enabled = !running && !measuring, onClick = { udp = false }, label = { Text("TCP") })
            }
            if (maxCh > 1 && fixedUrl == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !running && !measuring && channel > 1, onClick = { channel-- }) { Text("−") }
                    Text("Kanał $channel z $maxCh", color = cs.onSurface)
                    OutlinedButton(enabled = !running && !measuring && channel < maxCh, onClick = { channel++ }) { Text("+") }
                }
            }
            Button(enabled = !measuring, onClick = {
                if (running) running = false
                else if (creds == null) { wantLoss = false; failed = false; asking = true }
                else start()
            }, modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "Stop" else "Start")
            }
            OutlinedButton(enabled = !running, onClick = {
                if (creds == null) { wantLoss = true; failed = false; asking = true }
                else {
                    if (!measuring) { error = ""; report = ""; lossReport = "" }
                    measuring = !measuring
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(if (measuring) "Zakończ pomiar" else "Zmierz straty pakietów (UDP)") }
            if (error.isNotEmpty()) Text(error, fontSize = 13.sp, color = cs.error)
            if (!running && !measuring) TextButton(onClick = { failed = false; wantLoss = false; asking = true }) { Text("Inny login i hasło") }
            val result = lossReport.ifEmpty { report }
            if (result.isNotEmpty()) {
                AppCard(Modifier.fillMaxWidth()) { Text(result, Modifier.padding(16.dp), color = cs.onSurface) }
                if (!running && !measuring) OutlinedButton(onClick = {
                    val kind = if (lossReport.isNotEmpty()) "Pomiar strat UDP" else "Test obrazu"
                    val transport = if (lossReport.isNotEmpty()) "" else ", " + (if (udp) "UDP" else "TCP")
                    val which = if (fixedUrl != null) "" else ", kanał $channel, strumień " + (if (main) "główny" else "pomocniczy")
                    val head = "$kind $ip $model$which$transport\n"
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, head + result)
                    ctx.startActivity(Intent.createChooser(send, "Udostępnij wynik"))
                }, modifier = Modifier.fillMaxWidth()) { Text("Udostępnij wynik") }
            }
            SubText("Płynność oceniaj po wyświetlanych FPS (porównaj z ustawieniem kamery); „Klatki zgubione” przy niektórych urządzeniach zawyżają braki. Liczniki podglądu nie pokazują pakietów zgubionych po UDP. Do tego służy „Zmierz straty pakietów”: pobiera strumień bez wyświetlania obrazu i liczy braki na drodze kamera–telefon.")
        }
    }

    if (asking) CamLoginDialog(ip, failed, onDismiss = { asking = false }) {
        login = it
        creds = it.creds
        asking = false
        error = ""
        if (wantLoss) { report = ""; lossReport = ""; measuring = true } else start()
    }
}
