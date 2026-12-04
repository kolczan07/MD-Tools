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
}
