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
}
