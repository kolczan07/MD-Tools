package pl.mdinstal.narzedzia

import android.util.Base64
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Liczy zgubione pakiety po numerach sekwencyjnych RTP (16 bitów, z zawijaniem). */
internal class SeqCounter {
    var received = 0L
        private set
    var lost = 0L
        private set
    var gaps = 0L
        private set
    var longest = 0
        private set
    var late = 0L
        private set
    private var highest = -1

    fun add(seq: Int) {
        if (highest < 0) { highest = seq; received = 1; return }
        val delta = (seq - highest) and 0xFFFF
        if (delta == 0) return
        received++
        if (delta < 0x8000) {
            val gap = delta - 1
            if (gap > 0) { lost += gap; gaps++; longest = maxOf(longest, gap) }
            highest = seq
        } else {
            // spóźniony pakiet (zmieniona kolejność) — wcześniej policzony jako zgubiony
            late++
            if (lost > 0) lost--
        }
    }

    fun lossPercent(): Double = if (received + lost == 0L) 0.0 else lost * 100.0 / (received + lost)
}

/** Adres ścieżki wideo z SDP (odpowiedź na DESCRIBE). */
internal fun videoControlUrl(sdp: String, base: String): String {
    var inVideo = false
    for (line in sdp.lines().map { it.trim() }) {
        if (line.startsWith("m=")) inVideo = line.startsWith("m=video")
        else if (inVideo && line.startsWith("a=control:")) {
            val c = line.removePrefix("a=control:")
            return when {
                c.startsWith("rtsp://") -> c
                c == "*" -> base
                else -> base.trimEnd('/') + "/" + c
            }
        }
    }
    return base
}

private class RtspReply(val code: Int, val headers: List<Pair<String, String>>, val body: String) {
    fun header(name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second
    fun all(name: String) = headers.filter { it.first.equals(name, true) }.map { it.second }
}

/** Minimalny klient RTSP: tylko tyle, żeby poprosić kamerę o strumień po UDP. */
private class Rtsp(private val socket: Socket, private val user: String, private val pwd: String) {
    private val input = socket.getInputStream().buffered()
    private var seq = 0
    private var challenge: String? = null
    var session: String? = null

    fun send(method: String, url: String, extra: List<String> = emptyList()) {
        val sb = StringBuilder("$method $url RTSP/1.0\r\nCSeq: ${++seq}\r\nUser-Agent: MD-Tools\r\n")
        challenge?.let { sb.append("Authorization: ").append(authorization(it, method, url)).append("\r\n") }
        session?.let { sb.append("Session: ").append(it).append("\r\n") }
        extra.forEach { sb.append(it).append("\r\n") }
        sb.append("\r\n")
        socket.getOutputStream().apply { write(sb.toString().toByteArray()); flush() }
    }

    fun request(method: String, url: String, extra: List<String> = emptyList()): RtspReply {
        send(method, url, extra)
        var r = read()
        // Jedna próba z hasłem. Po odrzuceniu nie ponawiamy, żeby nie zablokować kamery.
        if (r.code == 401 && challenge == null) {
            val offered = r.all("WWW-Authenticate")
            challenge = offered.firstOrNull { it.startsWith("Digest", true) } ?: offered.firstOrNull()
                ?: error("Kamera żąda logowania w nieznany sposób.")
            send(method, url, extra)
            r = read()
        }
        if (r.code == 401) error("Kamera odrzuciła login lub hasło. Nie ponawiam.")
        if (r.code != 200) error("Kamera odpowiedziała kodem ${r.code} na $method.")
        return r
    }

    /** Wyrzuca odpowiedzi na podtrzymanie sesji bez blokowania odbioru. */
    fun drain() {
        while (input.available() > 0) input.skip(input.available().toLong())
    }

    private fun line(s: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = s.read()
            if (c < 0) error("Kamera zamknęła połączenie.")
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 4096) error("Nieprawidłowa odpowiedź kamery.")
        }
    }

    private fun read(): RtspReply {
        var status = line(input)
        while (status.isEmpty()) status = line(input)
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: error("Nieprawidłowa odpowiedź kamery.")
        val headers = mutableListOf<Pair<String, String>>()
        while (true) {
            val l = line(input)
            if (l.isEmpty()) break
            headers.add(l.substringBefore(':').trim() to l.substringAfter(':', "").trim())
        }
        val len = headers.firstOrNull { it.first.equals("Content-Length", true) }?.second?.toIntOrNull() ?: 0
        val body = ByteArray(len.coerceIn(0, 65536))
        var done = 0
        while (done < body.size) {
            val n = input.read(body, done, body.size - done)
            if (n < 0) break
            done += n
        }
        return RtspReply(code, headers, String(body, 0, done))
    }

    private fun authorization(ch: String, method: String, url: String): String {
        if (!ch.startsWith("Digest", true))
            return "Basic " + Base64.encodeToString("$user:$pwd".toByteArray(), Base64.NO_WRAP)
        fun param(name: String) = Regex("""\b$name="?([^",]*)""", RegexOption.IGNORE_CASE).find(ch)?.groupValues?.get(1)
        val realm = param("realm") ?: ""
        val nonce = param("nonce") ?: ""
        val algorithm = param("algorithm") ?: "MD5"
        fun hash(s: String) = MessageDigest.getInstance(if (algorithm.startsWith("SHA-256", true)) "SHA-256" else "MD5")
            .digest(s.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val ha1 = hash("$user:$realm:$pwd")
        val ha2 = hash("$method:$url")
        val head = "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$url\", algorithm=$algorithm"
        return if (param("qop")?.contains("auth") == true) {
            val cnonce = "%08x".format(Random.nextInt())
            val nc = "%08x".format(seq)
            "$head, qop=auth, nc=$nc, cnonce=\"$cnonce\", response=\"${hash("$ha1:$nonce:$nc:$cnonce:$ha2")}\""
        } else "$head, response=\"${hash("$ha1:$nonce:$ha2")}\""
    }
}

private fun udpPair(): Pair<DatagramSocket, DatagramSocket> {
    repeat(20) {
        val port = Random.nextInt(20000, 30000) * 2
        var first: DatagramSocket? = null
        try {
            first = DatagramSocket(port)
            return first to DatagramSocket(port + 1)
        } catch (e: Exception) {
            first?.close()
        }
    }
    error("Nie udało się otworzyć portów UDP.")
}

/**
 * Pobiera strumień kamery po UDP (bez dekodowania obrazu) i co sekundę oddaje raport strat.
 * Działa do anulowania korutyny.
 */
internal suspend fun measureRtpLoss(url: String, user: String, pwd: String, onReport: (String) -> Unit): Unit =
    withContext<Unit>(Dispatchers.IO) {
        val address = java.net.URI(url)
        val ip = address.host ?: error("Nieprawidłowy adres strumienia.")
        val tcp = Socket()
        var sockets: Pair<DatagramSocket, DatagramSocket>? = null
        var rtsp: Rtsp? = null
        try {
            tcp.connect(InetSocketAddress(ip, if (address.port > 0) address.port else 554), 5000)
            tcp.soTimeout = 5000
            val client = Rtsp(tcp, user, pwd)
            val describe = client.request("DESCRIBE", url, listOf("Accept: application/sdp"))
            val base = describe.header("Content-Base") ?: url
            val track = videoControlUrl(describe.body, base)
            val pair = udpPair()
            sockets = pair
            val rtp = pair.first
            rtp.receiveBufferSize = 4 * 1024 * 1024
            rtp.soTimeout = 200
            val port = rtp.localPort
            val setup = client.request("SETUP", track, listOf("Transport: RTP/AVP;unicast;client_port=$port-${port + 1}"))
            client.session = setup.header("Session")?.substringBefore(';') ?: error("Kamera nie otworzyła sesji.")
            rtsp = client
            val camera = InetAddress.getByName(ip)
            // pusty pakiet w stronę kamery otwiera drogę przez zapory i tunele
            Regex("""server_port=(\d+)""").find(setup.header("Transport") ?: "")?.groupValues?.get(1)?.toIntOrNull()?.let {
                try { rtp.send(DatagramPacket(ByteArray(4), 4, camera, it)) } catch (e: Exception) { }
            }
            client.request("PLAY", base, listOf("Range: npt=0.000-"))

            val buf = ByteArray(65536)
            val packet = DatagramPacket(buf, buf.size)
            val counter = SeqCounter()
            var ssrc: Int? = null
            val begin = System.nanoTime()
            var lastReport = begin
            var lastKeep = begin
            var bytes = 0L
            var lastBytes = 0L
            val pl = Locale("pl", "PL")
            while (true) {
                ensureActive()
                try {
                    packet.length = buf.size
                    rtp.receive(packet)
                    if (packet.address == camera && packet.length >= 12 && (buf[0].toInt() and 0xC0) == 0x80) {
                        val source = ((buf[8].toInt() and 0xFF) shl 24) or ((buf[9].toInt() and 0xFF) shl 16) or
                            ((buf[10].toInt() and 0xFF) shl 8) or (buf[11].toInt() and 0xFF)
                        if (ssrc == null) ssrc = source
                        if (source == ssrc) {
                            counter.add(((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF))
                            bytes += packet.length
                        }
                    }
                } catch (e: SocketTimeoutException) { }
                val now = System.nanoTime()
                if (now - lastReport >= 1_000_000_000L) {
                    val secs = (now - begin) / 1e9
                    val mbit = (bytes - lastBytes) * 8.0 / ((now - lastReport) / 1e9) / 1e6
                    val avg = bytes * 8.0 / secs / 1e6
                    onReport(
                        "Czas: ${secs.toInt()} s\n" +
                            "Przepływność: " + String.format(pl, "%.2f", mbit) + " Mbit/s (śr. " + String.format(pl, "%.2f", avg) + ")\n" +
                            "Pakiety odebrane: ${counter.received}\n" +
                            "Pakiety zgubione: ${counter.lost} (" + String.format(pl, "%.2f", counter.lossPercent()) + "%)\n" +
                            "Przerwy: ${counter.gaps}   Najdłuższa: ${counter.longest} pak.\n" +
                            "Poza kolejnością: ${counter.late}\n" +
                            "Bufor odbioru: ${rtp.receiveBufferSize / 1024} KB" +
                            if (counter.received == 0L && secs > 5) "\nNic nie dociera po UDP (VPN, zapora albo inna podsieć)." else ""
                    )
                    lastReport = now
                    lastBytes = bytes
                }
                if (now - lastKeep >= 20_000_000_000L) {
                    client.send("GET_PARAMETER", base)
                    lastKeep = now
                }
                client.drain()
            }
        } finally {
            try { rtsp?.send("TEARDOWN", url) } catch (e: Exception) { }
            sockets?.first?.close()
            sockets?.second?.close()
            try { tcp.close() } catch (e: Exception) { }
        }
    }
