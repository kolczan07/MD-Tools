package pl.mdinstal.narzedzia

import android.content.Context
import android.net.wifi.WifiManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

// ONVIF tylko do odczytu: wyszukanie, lista profili i adresy strumieni. Niczego w urządzeniu nie zmieniamy.

internal data class OnvifDevice(val ip: String, val serviceUrl: String, val name: String)

internal data class OnvifStream(val label: String, val url: String)

private class OnvifProfile(val token: String, val label: String)

// ───────────── XML ─────────────

private fun parseXml(xml: String): Element? = try {
    if (xml.contains("<!DOCTYPE", ignoreCase = true)) null
    else DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(ByteArrayInputStream(xml.trim().toByteArray())).documentElement
} catch (e: Exception) {
    null
}

private fun Element.all(name: String): List<Element> {
    val n = getElementsByTagNameNS("*", name)
    return (0 until n.length).map { n.item(it) as Element }
}

private fun Element.text(name: String): String? = all(name).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }

/** Podmienia host w adresie z urządzenia na ten, pod którym je widzimy (VPN, NAT, kilka interfejsów). */
internal fun withHost(url: String, host: String): String {
    val m = Regex("""^([a-zA-Z]+://)(?:[^/@]*@)?(\[[^\]]*]|[^/:?]+)(.*)$""").find(url.trim()) ?: return url
    return m.groupValues[1] + host + m.groupValues[3]
}

internal fun parseProbeMatch(xml: String, senderIp: String): OnvifDevice? {
    val root = parseXml(xml) ?: return null
    if (root.all("ProbeMatch").isEmpty()) return null
    val addresses = (root.text("XAddrs") ?: return null).split(Regex("\\s+"))
    val service = addresses.firstOrNull { it.startsWith("http://") && it.contains("//$senderIp") }
        ?: addresses.firstOrNull { it.startsWith("http://") } ?: return null
    val scopes = root.text("Scopes") ?: ""
    if (!scopes.contains("onvif", true) && !service.contains("onvif", true)) return null
    fun scope(key: String) = Regex("""onvif://www\.onvif\.org/$key/(\S+)""").find(scopes)?.groupValues?.get(1)
        ?.let { try { URLDecoder.decode(it, "UTF-8") } catch (e: Exception) { it } }
    val name = listOfNotNull(scope("name"), scope("hardware")).distinct().joinToString(" ").ifEmpty { "Urządzenie ONVIF" }
    return OnvifDevice(senderIp, withHost(service, senderIp), name)
}

private fun parseProfiles(root: Element): List<OnvifProfile> = root.all("Profiles").mapNotNull { p ->
    val token = p.getAttribute("token").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    val video = p.all("VideoEncoderConfiguration").firstOrNull()
    val parts = listOfNotNull(
        p.text("Name") ?: token,
        video?.text("Encoding"),
        video?.let { v -> v.text("Width")?.let { w -> "$w×${v.text("Height") ?: "?"}" } },
        video?.text("FrameRateLimit")?.let { "$it fps" }
    )
    OnvifProfile(token, parts.joinToString(" · "))
}

// ───────────── Logowanie WS-UsernameToken ─────────────

internal fun passwordDigest(nonce: ByteArray, created: String, password: String): ByteArray =
    MessageDigest.getInstance("SHA-1").digest(nonce + created.toByteArray() + password.toByteArray())

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)

private fun securityHeader(user: String, pwd: String, deviceNow: Date): String {
    val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(deviceNow)
    val wss = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss"
    return "<s:Header><Security s:mustUnderstand=\"1\" xmlns=\"$wss-wssecurity-secext-1.0.xsd\"><UsernameToken>" +
        "<Username>${esc(user)}</Username>" +
        "<Password Type=\"$wss-username-token-profile-1.0#PasswordDigest\">${b64(passwordDigest(nonce, created, pwd))}</Password>" +
        "<Nonce EncodingType=\"$wss-soap-message-security-1.0#Base64Binary\">${b64(nonce)}</Nonce>" +
        "<Created xmlns=\"$wss-wssecurity-utility-1.0.xsd\">$created</Created>" +
        "</UsernameToken></Security></s:Header>"
}

// ───────────── HTTP ─────────────

private fun dechunk(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    var i = 0
    while (i < data.size) {
        var j = i
        while (j < data.size && data[j] != '\n'.code.toByte()) j++
        val size = String(data, i, j - i).trim().substringBefore(';').toIntOrNull(16) ?: break
        if (size <= 0) break
        val start = j + 1
        out.write(data, start, minOf(size, data.size - start).coerceAtLeast(0))
        i = start + size + 2
    }
    return out.toByteArray()
}

/** Odpowiedź HTTP → kod i treść. */
internal fun parseHttp(raw: ByteArray): Pair<Int, String> {
    val text = String(raw, Charsets.ISO_8859_1)
    val split = text.indexOf("\r\n\r\n")
    if (split < 0) return 0 to ""
    val head = text.substring(0, split)
    val code = head.substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull() ?: 0
    var body = raw.copyOfRange(split + 4, raw.size)
    if (Regex("(?i)transfer-encoding:\\s*chunked").containsMatchIn(head)) body = dechunk(body)
    return code to String(body, Charsets.UTF_8)
}

/**
 * Zapytanie po zwykłym gnieździe: urządzenia w sieci lokalnej mówią po HTTP, a nie chcemy
 * dla nich włączać nieszyfrowanego ruchu w całej aplikacji.
 */
private fun httpPost(url: String, body: String): Pair<Int, String> {
    val u = URI(url)
    require(u.scheme.equals("http", true)) { "Obsługiwany jest tylko adres http://" }
    val host = u.host ?: error("Nieprawidłowy adres urządzenia.")
    val port = if (u.port > 0) u.port else 80
    Socket().use { s ->
        s.connect(InetSocketAddress(host, port), 5000)
        s.soTimeout = 5000
        val data = body.toByteArray()
        val head = "POST ${u.rawPath?.ifEmpty { "/" } ?: "/"} HTTP/1.1\r\nHost: $host:$port\r\n" +
            "Content-Type: application/soap+xml; charset=utf-8\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply { write(head.toByteArray()); write(data); flush() }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        val input = s.getInputStream()
        try {
            while (out.size() < 1_000_000) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                // niektóre urządzenia nie zamykają połączenia — kończymy po całej kopercie
                if (String(buf, 0, n, Charsets.ISO_8859_1).contains("Envelope>")) break
            }
        } catch (e: java.net.SocketTimeoutException) {
            if (out.size() == 0) throw e
        }
        return parseHttp(out.toByteArray())
    }
}

private fun soap(url: String, request: String, header: String = ""): Element {
    val envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\">" +
        "$header<s:Body>$request</s:Body></s:Envelope>"
    val (code, body) = httpPost(url, envelope)
    if (code == 401 || body.contains("NotAuthorized") || body.contains("FailedAuthentication"))
        error("Urządzenie odrzuciło login lub hasło (użytkownik ONVIF). Nie ponawiam.")
    val root = parseXml(body)
    if (code != 200 || root == null) {
        val reason = root?.text("Text")
        error("Błąd ONVIF (HTTP $code)" + (reason?.let { ": $it" } ?: ". Sprawdź, czy ONVIF jest włączony."))
    }
    return root
}

private fun deviceTime(serviceUrl: String): Date = try {
    val r = soap(serviceUrl, "<GetSystemDateAndTime xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>")
    val utc = r.all("UTCDateTime").first()
    fun n(k: String) = utc.text(k)!!.toInt()
    Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(n("Year"), n("Month") - 1, n("Day"), n("Hour"), n("Minute"), n("Second"))
    }.time
} catch (e: java.io.IOException) {
    throw e
} catch (e: Exception) {
    Date()
}

/** Lista strumieni urządzenia. Przy złym haśle kończy się na pierwszym zapytaniu z logowaniem. */
internal suspend fun onvifStreams(device: OnvifDevice, user: String, pwd: String): List<OnvifStream> = withContext(Dispatchers.IO) {
    val start = deviceTime(device.serviceUrl)
    val begin = System.currentTimeMillis()
    // zegar urządzenia bywa przestawiony, a skrót hasła zawiera czas — liczymy według urządzenia
    fun auth() = securityHeader(user, pwd, Date(start.time + System.currentTimeMillis() - begin))
    val caps = soap(device.serviceUrl, "<GetCapabilities xmlns=\"http://www.onvif.org/ver10/device/wsdl\"><Category>Media</Category></GetCapabilities>", auth())
    val media = caps.all("Media").firstOrNull()?.text("XAddr")?.let { withHost(it, device.ip) }
        ?: error("Urządzenie nie udostępnia usługi Media.")
    val ns = "http://www.onvif.org/ver10/media/wsdl"
    val profiles = parseProfiles(soap(media, "<GetProfiles xmlns=\"$ns\"/>", auth())).take(16)
    if (profiles.isEmpty()) error("Brak profili wideo.")
    profiles.mapNotNull { p ->
        val r = soap(
            media,
            "<GetStreamUri xmlns=\"$ns\"><StreamSetup><Stream xmlns=\"http://www.onvif.org/ver10/schema\">RTP-Unicast</Stream>" +
                "<Transport xmlns=\"http://www.onvif.org/ver10/schema\"><Protocol>RTSP</Protocol></Transport></StreamSetup>" +
                "<ProfileToken>${esc(p.token)}</ProfileToken></GetStreamUri>",
            auth()
        )
        r.text("Uri")?.let { OnvifStream(p.label, withHost(it, device.ip)) }
    }
}

// ───────────── Wyszukiwanie (WS-Discovery) ─────────────

internal suspend fun onvifScan(ctx: Context, onFound: (OnvifDevice) -> Unit) = withContext(Dispatchers.IO) {
    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    val lock = wm.createMulticastLock("md-onvif").apply { setReferenceCounted(false); acquire() }
    var sock: MulticastSocket? = null
    try {
        val group = InetAddress.getByName("239.255.255.250")
        val s = MulticastSocket(0).apply {
            soTimeout = 400
            lanInterface()?.let { networkInterface = it }
        }
        sock = s
        val probe = ("<?xml version=\"1.0\" encoding=\"utf-8\"?><e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\"" +
            " xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\"" +
            " xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\"><e:Header><w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID>" +
            "<w:To e:mustUnderstand=\"true\">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>" +
            "<w:Action e:mustUnderstand=\"true\">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>" +
            "<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>").toByteArray()
        val seen = HashSet<String>()
        val buf = ByteArray(16384)
        val end = System.currentTimeMillis() + 6000
        var nextProbe = 0L
        while (isActive && System.currentTimeMillis() < end) {
            val now = System.currentTimeMillis()
            if (now >= nextProbe) {
                try { s.send(DatagramPacket(probe, probe.size, group, 3702)) } catch (e: Exception) { }
                nextProbe = now + 2000
            }
            try {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val ip = p.address.hostAddress ?: continue
                val d = parseProbeMatch(String(p.data, 0, p.length, Charsets.UTF_8), ip) ?: continue
                if (seen.add(d.ip)) withContext(Dispatchers.Main) { onFound(d) }
            } catch (e: java.net.SocketTimeoutException) {
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
    } finally {
        try { sock?.close() } catch (e: Exception) { }
        try { lock.release() } catch (e: Exception) { }
    }
}

// ───────────── Ekran urządzenia ─────────────

@Composable
internal fun OnvifScreen(device: OnvifDevice, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var streams by remember { mutableStateOf<List<OnvifStream>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(Prefs.camCredsFor(ctx, device.ip) == null) }
    var login by remember { mutableStateOf<CamLogin?>(null) }
    var open by remember { mutableStateOf<OnvifStream?>(null) }

    fun load() {
        val c = login?.creds ?: Prefs.camCredsFor(ctx, device.ip) ?: run { asking = true; return }
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                streams = onvifStreams(device, c.first, c.second)
                login?.save(ctx, device.ip)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (e is java.io.IOException) "Brak odpowiedzi od urządzenia (${device.serviceUrl})." else e.message ?: "Błąd ONVIF."
                if (error.contains("odrzuciło")) asking = true
            } finally {
                busy = false
            }
        }
    }

    open?.let { s ->
        BackHandler { open = null }
        StreamTestScreen(device.ip, s.label, onBack = { open = null }, fixedUrl = s.url)
        return
    }

    AppScaffold("ONVIF", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("${device.ip}  ${device.name}", fontWeight = FontWeight.Bold, color = cs.onBackground)
            SubText("Tylko odczyt: lista profili i adresy strumieni.")
            Button(enabled = !busy, onClick = { load() }, modifier = Modifier.fillMaxWidth()) {
                Text(if (streams.isEmpty()) "Pobierz strumienie" else "Odśwież")
            }
            OutlinedButton(enabled = !busy, onClick = { asking = true }, modifier = Modifier.fillMaxWidth()) { Text("Dane logowania") }
            if (busy) CircularProgressIndicator()
            if (error.isNotEmpty()) Text(error, fontSize = 13.sp, color = cs.error)
            streams.forEach { s ->
                AppCard(Modifier.fillMaxWidth(), onClick = { open = s }) {
                    Column(Modifier.padding(14.dp)) {
                        Text(s.label, fontWeight = FontWeight.Bold, color = cs.onSurface)
                        SubText(s.url)
                    }
                }
            }
        }
    }

    if (asking) CamLoginDialog(device.ip, failed = error.isNotEmpty(), onDismiss = { asking = false }) {
        login = it
        asking = false
        load()
    }
}
