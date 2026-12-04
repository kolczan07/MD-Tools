package pl.mdinstal.narzedzia

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ───────────────────────────── PING / TRASA ─────────────────────────────
// Korzystamy z systemowego /system/bin/ping (ICMP bez roota). Android nie ma traceroute,
// więc trasę wyznaczamy kolejnymi pingami z rosnącym TTL. Tylko IPv4.

internal val TIME_RE = Regex("time[=<]\\s*([0-9.]+)\\s*ms")
internal val HOP_RE = Regex("From (?:\\S+ \\()?([0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+)")

private fun runPing(vararg args: String): String {
    val p = ProcessBuilder(listOf("/system/bin/ping", "-n") + args).redirectErrorStream(true).start()
    return try {
        p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }
    } finally {
        p.destroy()
    }
}

/** Czas odpowiedzi w ms albo null, gdy pakiet przepadł. */
internal fun pingOnce(ip: String, size: Int = 56): Float? =
    TIME_RE.find(runPing("-c", "1", "-W", "1", "-s", size.toString(), ip))?.groupValues?.get(1)?.toFloatOrNull()

internal fun resolve4(host: String): String =
    InetAddress.getAllByName(host).firstOrNull { it is Inet4Address }?.hostAddress
        ?: throw java.net.UnknownHostException(host)

/** Adres bramy domyślnej aktywnej sieci (router), jeśli da się go odczytać. */
private fun gateway(ctx: Context): String? {
    val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
    val lp = cm.getLinkProperties(cm.activeNetwork ?: return null) ?: return null
    return lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
}

internal fun ms(v: Float): String = String.format(Locale("pl", "PL"), if (v < 10f) "%.1f ms" else "%.0f ms", v)

internal class PingStats {
    var sent = 0
    var received = 0
    var min = Float.MAX_VALUE
    var max = 0f
    private var sum = 0.0
    private var jitterSum = 0.0
    private var jitterN = 0
    private var prev: Float? = null
    var streak = 0
    var longestStreak = 0

    fun add(t: Float?) {
        sent++
        if (t == null) {
            streak++
            longestStreak = maxOf(longestStreak, streak)
            return
        }
        streak = 0
        received++
        sum += t
        min = minOf(min, t)
        max = maxOf(max, t)
        prev?.let { jitterSum += abs(t - it); jitterN++ }
        prev = t
    }

    val lost get() = sent - received
    val lossPercent get() = if (sent == 0) 0.0 else lost * 100.0 / sent
    val avg get() = if (received == 0) 0f else (sum / received).toFloat()

    fun summary(): String {
        val pct = lossPercent
        val head = "Wysłane: $sent   Odebrane: $received\nUtracone: $lost (" + String.format(Locale("pl", "PL"), "%.1f", pct) + "%)" +
            "\nNajdłuższa seria strat: $longestStreak"
        if (received == 0) return head
        val jitter = if (jitterN == 0) 0f else (jitterSum / jitterN).toFloat()
        return head + "\nMin / śr. / maks.: ${ms(min)} / ${ms(avg)} / ${ms(max)}\nJitter: ${ms(jitter)}"
    }
}

@Composable
fun PingScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("8.8.8.8") }
    var trace by remember { mutableStateOf(false) }
    // 0 = bez końca (do przycisku Stop)
    var count by remember { mutableIntStateOf(10) }
    var job by remember { mutableStateOf<Job?>(null) }
    var summary by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val lines = remember { mutableStateListOf<String>() }
    val running = job != null
    val router = remember { gateway(ctx) }

    // W czasie testu ekran nie gaśnie.
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    fun start() {
        val target = host.trim()
        // Spacja albo „-” na początku mogłyby zostać potraktowane jak opcja polecenia.
        if (target.isEmpty() || target.startsWith("-") || target.any { it.isWhitespace() }) {
            error = "Wpisz adres IP albo nazwę hosta."
            return
        }
        lines.clear()
        summary = ""
        error = ""
        val doTrace = trace
        val n = count
        job = scope.launch {
            try {
                val ip = withContext(Dispatchers.IO) { resolve4(target) }
                lines.add(if (doTrace) "Trasa do $target ($ip)" else "Ping $target ($ip)")
                if (doTrace) {
                    var silent = 0
                    var reached = false
                    var ttl = 1
                    while (ttl <= 30 && !reached && silent < 6) {
                        ensureActive()
                        val (hop, time) = withContext(Dispatchers.IO) {
                            val out = runPing("-c", "1", "-W", "1", "-t", ttl.toString(), ip)
                            val direct = TIME_RE.find(out)?.groupValues?.get(1)?.toFloatOrNull()
                            if (direct != null) ip to direct
                            else {
                                val h = HOP_RE.find(out)?.groupValues?.get(1)
                                // Czas do węzła mierzymy osobnym pingiem; część routerów na niego nie odpowiada.
                                h to h?.let { pingOnce(it) }
                            }
                        }
                        reached = hop == ip
                        silent = if (hop == null) silent + 1 else 0
                        lines.add("%2d  %s".format(ttl, if (hop == null) "*  brak odpowiedzi" else hop + "   " + (time?.let { ms(it) } ?: "—")))
                        ttl++
                    }
                    summary = if (reached) "Cel osiągnięty po ${ttl - 1} skokach." else "Nie dotarłem do celu (węzły lub cel mogą blokować ICMP)."
                } else {
                    val stats = PingStats()
                    var i = 0
                    while (n == 0 || i < n) {
                        ensureActive()
                        val started = SystemClock.elapsedRealtime()
                        val t = withContext(Dispatchers.IO) { pingOnce(ip) }
                        i++
                        stats.add(t)
                        lines.add("#$i  " + (t?.let { ms(it) } ?: "UTRACONY"))
                        if (lines.size > 201) lines.removeAt(1)
                        summary = stats.summary()
                        val wait = 500L - (SystemClock.elapsedRealtime() - started)
                        if ((n == 0 || i < n) && wait > 0) delay(wait)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.net.UnknownHostException) {
                error = "Nie znaleziono hosta: $target"
            } catch (e: Exception) {
                error = "Błąd: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                job = null
            }
        }
    }

    AppScaffold("Ping i trasa", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LabeledField("Adres IP lub nazwa:", host, { host = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                router?.let { r -> FilterChip(selected = host == r, onClick = { host = r }, label = { Text("Router") }) }
                FilterChip(selected = host == "8.8.8.8", onClick = { host = "8.8.8.8" }, label = { Text("Google") })
                FilterChip(selected = host == "1.1.1.1", onClick = { host = "1.1.1.1" }, label = { Text("Cloudflare") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !trace, enabled = !running, onClick = { trace = false }, label = { Text("Ping / straty") })
                FilterChip(selected = trace, enabled = !running, onClick = { trace = true }, label = { Text("Trasa (tracert)") })
            }
            if (!trace) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(10, 100, 500, 0).forEach { c ->
                        FilterChip(selected = count == c, enabled = !running, onClick = { count = c }, label = { Text(if (c == 0) "∞" else c.toString()) })
                    }
                }
            }
            Button(onClick = { val j = job; if (j != null) j.cancel() else start() }, modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "Stop" else "Start")
            }
            if (error.isNotEmpty()) Text(error, fontSize = 13.sp, color = cs.error)
            if (summary.isNotEmpty()) {
                AppCard(Modifier.fillMaxWidth()) {
                    Text(summary, Modifier.padding(16.dp), fontWeight = FontWeight.Bold, color = cs.onSurface)
                }
            }
            if (lines.isNotEmpty()) {
                if (!running) {
                    OutlinedButton(onClick = {
                        val report = (lines + summary).joinToString("\n")
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                        ctx.startActivity(Intent.createChooser(send, "Udostępnij wynik"))
                    }, modifier = Modifier.fillMaxWidth()) { Text("Udostępnij wynik") }
                }
                // Ping: najnowsze na górze; trasa: w kolejności skoków.
                val shown = if (trace) lines.toList() else lines.asReversed().toList()
                Text(shown.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = cs.onSurface)
            }
        }
    }
}
