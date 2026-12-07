package pl.mdinstal.narzedzia

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test fun versionCompare() {
        assertTrue(Updater.isNewer("3.3", "3.2"))
        assertTrue(Updater.isNewer("3.10", "3.9"))
        assertFalse(Updater.isNewer("3.2", "3.2"))
        assertFalse(Updater.isNewer("3.2", "3.2-debug"))
    }

    @Test fun draftWithSignatureAndQuote() {
        val d = splitDraft("Cześć\r\n\r\n-- \r\nPozdrawiam\r\nMD\r\n\r\n1 gru, Jan napisał(a):\r\n> test")
        assertEquals("Cześć", d.body)
        assertEquals("Pozdrawiam\nMD", d.signature)
        assertEquals("1 gru, Jan napisał(a):\n> test", d.quote)
    }

    @Test fun draftPlain() {
        assertEquals(DraftParts("Sam tekst", "", ""), splitDraft("Sam tekst\n"))
    }

    @Test fun pingOutput() {
        assertEquals("14.2", TIME_RE.find("64 bytes from 8.8.8.8: icmp_seq=1 ttl=117 time=14.2 ms")?.groupValues?.get(1))
        assertEquals("192.168.1.1", HOP_RE.find("From 192.168.1.1: icmp_seq=1 Time to live exceeded")?.groupValues?.get(1))
        assertEquals("10.0.0.1", HOP_RE.find("From 10.0.0.1 icmp_seq=1 Time to live exceeded")?.groupValues?.get(1))
    }

    @Test fun pingStatistics() {
        val s = PingStats()
        listOf(10f, null, null, 20f).forEach { s.add(it) }
        assertEquals(2, s.lost)
        assertEquals(50.0, s.lossPercent, 0.001)
        assertEquals(2, s.longestStreak)
        assertEquals(15f, s.avg, 0.001f)
    }

    @Test fun rtpLossWithWrapAndReorder() {
        val c = SeqCounter()
        listOf(65534, 65535, 0, 3, 2, 4).forEach { c.add(it) }
        assertEquals(6L, c.received)
        assertEquals(1L, c.lost)
        assertEquals(2, c.longest)
        assertEquals(1L, c.late)
    }

    @Test fun sdpVideoControl() {
        val sdp = "v=0\r\na=control:*\r\nm=video 0 RTP/AVP 96\r\na=control:trackID=1\r\nm=audio 0 RTP/AVP 8\r\na=control:trackID=2\r\n"
        assertEquals("rtsp://1.2.3.4/ch/trackID=1", videoControlUrl(sdp, "rtsp://1.2.3.4/ch/"))
    }

    @Test fun onvifProbeAndHost() {
        val xml = "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\" xmlns:d=\"urn:d\"><e:Body><d:ProbeMatches><d:ProbeMatch>" +
            "<d:Scopes>onvif://www.onvif.org/name/HIKVISION%20X onvif://www.onvif.org/hardware/DS-1</d:Scopes>" +
            "<d:XAddrs>http://10.0.0.9/onvif/device_service http://192.168.0.5/onvif/device_service</d:XAddrs>" +
            "</d:ProbeMatch></d:ProbeMatches></e:Body></e:Envelope>"
        val d = parseProbeMatch(xml, "192.168.0.5")!!
        assertEquals("HIKVISION X DS-1", d.name)
        assertEquals("http://192.168.0.5/onvif/device_service", d.serviceUrl)
        assertEquals("rtsp://1.2.3.4:554/a?x=1&y=2", withHost("rtsp://u:p@10.0.0.9:554/a?x=1&y=2", "1.2.3.4"))
    }

    @Test fun chunkedHttp() {
        val raw = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2\r\nde\r\n0\r\n\r\n"
        assertEquals(200 to "abcde", parseHttp(raw.toByteArray()))
    }

    @Test fun spectrumFindsSineAndLevel() {
        val rate = 44100
        // Sinus 1 kHz o amplitudzie 0,5: wartość skuteczna ok. -9 dBFS, A-ważenie przy 1 kHz ok. 0 dB.
        val x = FloatArray(4096) { (0.5 * kotlin.math.sin(2 * Math.PI * 1000.0 * it / rate)).toFloat() }
        val r = analyzeSound(x, rate)
        assertEquals(1000.0, r.peakHz, 6.0)
        assertEquals(-9.03, r.dbaFs, 0.2)
        assertEquals(-9.03, r.dbzFs, 0.2)
    }

    @Test fun levelAngles() {
        val flat = levelReading(0f, 0f, 9.81f)
        assertTrue(flat.flat)
        assertEquals(0.0, flat.x, 0.01)
        val edge = levelReading(9.81f, 0.0f, 0f)
        assertFalse(edge.flat)
        assertEquals(1, edge.quadrant)
        assertEquals(0.0, edge.edge, 0.01)
        assertEquals(5.0, levelReading(0.855f, 9.773f, 0f).edge, 0.05)
    }

    @Test fun soundLogReport() {
        val log = SoundLog(frameMs = 250.0)
        listOf(-50.0, -50.0, -40.0).forEach { log.add(it, doubleArrayOf(it, -120.0)) }
        val r = log.report(94, true, 44.0, 48.0, 54.0)
        assertEquals(2, r.points.size)
        assertEquals(44.0, r.points[0].avg, 0.01)
        assertEquals(54.0, r.points[1].max, 0.01)
        assertEquals(0.75, r.seconds, 0.001)
        assertEquals(54.0, r.bandMax[0], 0.01)
        assertTrue(r.bandAvg[1].isNaN())
    }

    @Test fun paramNames() {
        assertEquals("Zbiornik buforowy zainstalowany", ParamNames.of("BufferTank"))
        assertEquals("Krzywa grzewcza przy -20°C", ParamNames.of("HeatingCurve-20"))
        assertEquals("XYZ", ParamNames.title("XYZ"))
    }

    @Test fun writeConfirmation() {
        val e = listOf(WriteEntry(0L, "A", "IndoorSP", "21"))
        val wait = checkWrites(e, "A", mapOf("IndoorSP" to 20), mapOf("IndoorSP" to 21), 1_000L)
        assertTrue(wait[0].pending)
        val ok = checkWrites(wait, "A", mapOf("IndoorSP" to 21.0), emptyMap(), 2_000L)
        assertEquals(2_000L, ok[0].confirmedAt)
        val later = checkWrites(ok, "A", mapOf("IndoorSP" to 22), emptyMap(), 3_000L)
        assertEquals("22", later[0].otherValue)
        val changed = checkWrites(e, "A", mapOf("IndoorSP" to 20), mapOf("IndoorSP" to 23), 120_000L)
        assertEquals("23", changed[0].otherValue)
        assertFalse(changed[0].pending)
    }

    @Test fun writeLogKeeps24Hours() {
        val h = 3_600_000L
        val e = WriteEntry(0L, "A", "IndoorSP", "21")
        assertEquals(listOf(e), recentWrites(listOf(e), 23 * h))
        assertTrue(recentWrites(listOf(e), 24 * h).isEmpty())
        val changed = e.copy(otherValue = "23", otherAt = 10 * h)
        assertEquals(listOf(changed), recentWrites(listOf(changed), 33 * h))
        assertTrue(recentWrites(listOf(changed), 34 * h).isEmpty())
    }
}
