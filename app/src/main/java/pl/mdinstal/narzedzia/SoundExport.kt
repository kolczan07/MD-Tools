package pl.mdinstal.narzedzia

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private const val STEP_MS = 500L
private const val MAX_POINTS = 28800 // 4 godziny po 0,5 s

/** Punkt wykresu: czas od początku, średni (energetycznie) i najwyższy poziom w przedziale. */
class SoundPoint(val sec: Double, val avg: Double, val max: Double)

class SoundReport(
    val startedAt: Long,
    val seconds: Double,
    val weightA: Boolean,
    val calibration: Int,
    val min: Double,
    val avg: Double,
    val max: Double,
    val peak: Double,
    val points: List<SoundPoint>,
    val bandHz: DoubleArray,
    val bandAvg: DoubleArray,
    val bandMax: DoubleArray
)

/**
 * Zbiera przebieg pomiaru (w dBFS; kalibracja dochodzi dopiero w raporcie).
 * Czas liczony z liczby ramek, więc przerwy (np. udostępnianie pliku) nie rozciągają wykresu.
 */
class SoundLog(private val frameMs: Double = 4096 * 1000.0 / 44100) {
    private val points = ArrayList<SoundPoint>()
    private var startedAt = 0L
    private var frames = 0
    private var bucketEnergy = 0.0
    private var bucketMax = -Double.MAX_VALUE
    private var bucketFrames = 0
    private var bandEnergy = DoubleArray(0)
    private var bandMax = DoubleArray(0)

    /** Średnie z ostatnich [n] przedziałów (dBFS), do wykresu na ekranie. */
    fun recent(n: Int): List<Double> = points.takeLast(n).map { it.avg }

    fun clear() {
        points.clear(); frames = 0; bucketEnergy = 0.0; bucketMax = -Double.MAX_VALUE; bucketFrames = 0
        bandEnergy = DoubleArray(0); bandMax = DoubleArray(0)
    }

    fun add(db: Double, bands: DoubleArray) {
        if (frames == 0) startedAt = System.currentTimeMillis()
        if (bandEnergy.size != bands.size) {
            bandEnergy = DoubleArray(bands.size)
            bandMax = DoubleArray(bands.size) { -Double.MAX_VALUE }
        }
        for (i in bands.indices) {
            bandEnergy[i] += 10.0.pow(bands[i] / 10)
            bandMax[i] = maxOf(bandMax[i], bands[i])
        }
        frames++
        bucketFrames++
        bucketEnergy += 10.0.pow(db / 10)
        bucketMax = maxOf(bucketMax, db)
        if (bucketFrames * frameMs >= STEP_MS) {
            if (points.size < MAX_POINTS) points.add(bucket())
            bucketEnergy = 0.0; bucketMax = -Double.MAX_VALUE; bucketFrames = 0
        }
    }

    private fun bucket() = SoundPoint(frames * frameMs / 1000, 10 * log10(bucketEnergy / bucketFrames), bucketMax)

    fun report(offset: Int, weightA: Boolean, min: Double, avg: Double, max: Double, peak: Double = max): SoundReport {
        val all = if (bucketFrames > 0 && points.size < MAX_POINTS) points + bucket() else points.toList()
        val n = bandEnergy.size
        return SoundReport(
            startedAt = startedAt,
            seconds = frames * frameMs / 1000,
            weightA = weightA,
            calibration = offset - 94,
            min = min, avg = avg, max = max, peak = peak,
            points = all.map { SoundPoint(it.sec, it.avg + offset, it.max + offset) },
            // Środek geometryczny pasma logarytmicznego 20 Hz – 20 kHz.
            bandHz = DoubleArray(n) { 20 * 1000.0.pow((it + 0.5) / n) },
            // Pasma bez żadnego prążka FFT (najniższe) mają -120 dBFS; pokazujemy je jako brak danych.
            bandAvg = DoubleArray(n) {
                val db = 10 * log10((bandEnergy[it] / frames).coerceAtLeast(1e-12))
                if (db <= -119) Double.NaN else db + offset
            },
            bandMax = DoubleArray(n) { if (bandMax[it] <= -119) Double.NaN else bandMax[it] + offset }
        )
    }
}

object SoundExport {
    private val pl = Locale("pl", "PL")
    private val blue = Color.rgb(25, 95, 165)
    private val red = Color.rgb(190, 60, 45)

    private fun num(v: Double) = if (v.isNaN()) "" else String.format(pl, "%.1f", v)
    private fun date(t: Long, pattern: String) = SimpleDateFormat(pattern, pl).format(Date(t))
    private fun unit(r: SoundReport) = if (r.weightA) "dB(A)" else "dB(Z)"
    private fun duration(s: Double) = String.format(pl, "%d:%02d", s.toInt() / 60, s.toInt() % 60)
    private fun hz(f: Double) = if (f >= 1000) String.format(pl, "%.1f kHz", f / 1000) else String.format(pl, "%.0f Hz", f)

    /** CSV pod polski Excel: średnik, przecinek dziesiętny, BOM. */
    fun csv(ctx: Context, r: SoundReport): File {
        val text = buildString {
            append('﻿')
            appendLine("Pomiar hałasu;${date(r.startedAt, "dd.MM.yyyy HH:mm:ss")}")
            appendLine("Czas pomiaru [s];${num(r.seconds)}")
            appendLine("Kalibracja [dB];${r.calibration}")
            appendLine("Minimum ${unit(r)};${num(r.min)}")
            appendLine("Średnia ${unit(r)};${num(r.avg)}")
            appendLine("Maksimum ${unit(r)};${num(r.max)}")
            appendLine("Szczyt chwilowy [dB];${num(r.peak)}")
            appendLine()
            appendLine("Czas [s];Średnia ${unit(r)};Max ${unit(r)}")
            r.points.forEach { appendLine("${num(it.sec)};${num(it.avg)};${num(it.max)}") }
            appendLine()
            appendLine("Spektrum (bez korekcji)")
            appendLine("Częstotliwość [Hz];Średnia [dB];Max [dB]")
            for (i in r.bandHz.indices) appendLine("${num(r.bandHz[i])};${num(r.bandAvg[i])};${num(r.bandMax[i])}")
        }
        val dir = File(ctx.cacheDir, "pdf").apply { mkdirs() }
        return File(dir, "Halas_${date(r.startedAt, "yyyyMMdd_HHmm")}.csv").apply { writeText(text) }
    }

    fun pdf(ctx: Context, r: SoundReport): File =
        PdfUtil.write(ctx, "Halas_${date(r.startedAt, "yyyyMMdd_HHmm")}.pdf", 595, 842) { draw(it, r) }

    private fun draw(c: Canvas, r: SoundReport) {
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 10f }
        val bold = Paint(text).apply { typeface = Typeface.DEFAULT_BOLD }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.LTGRAY; strokeWidth = 0.5f }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blue }
        val peak = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red; strokeWidth = 1f }

        c.drawText("Raport z pomiaru hałasu – MD-INSTAL", 40f, 50f, Paint(bold).apply { textSize = 16f })
        c.drawText(
            "${date(r.startedAt, "dd.MM.yyyy HH:mm")}   czas pomiaru ${duration(r.seconds)}   kalibracja ${r.calibration} dB",
            40f, 68f, text
        )
        listOf("Najniższy" to r.min, "Średni" to r.avg, "Najwyższy" to r.max, "Szczyt chwilowy" to r.peak).forEachIndexed { i, (label, v) ->
            val x = 40f + i * 132f
            c.drawText(label, x, 94f, text)
            c.drawText("${num(v)} ${if (i < 3) unit(r) else "dB"}", x, 114f, Paint(bold).apply { textSize = 18f })
        }

        val left = 68f
        val right = 555f

        // Wykres poziomu w czasie; skala co 10 dB dopasowana do danych.
        c.drawText("Poziom hałasu w czasie [${unit(r)}]  (niebieski: średni, czerwony: szczyty)", 40f, 146f, bold)
        val top = 156f
        val bottom = 336f
        val lo = floor((r.points.minOfOrNull { it.avg } ?: r.min) / 10).toInt() * 10
        val hi = maxOf(lo + 20, ceil((r.points.maxOfOrNull { it.max } ?: r.max) / 10).toInt() * 10)
        fun y(v: Double) = bottom - ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f) * (bottom - top)
        for (v in lo..hi step 10) {
            c.drawLine(left, y(v.toDouble()), right, y(v.toDouble()), line)
            c.drawText("$v", 40f, y(v.toDouble()) + 3f, text)
        }
        val total = r.points.lastOrNull()?.sec ?: 1.0
        fun x(s: Double) = left + (s / total).toFloat() * (right - left)
        val avgLine = Paint(fill).apply { strokeWidth = 1.2f }
        r.points.zipWithNext { a, b ->
            c.drawLine(x(a.sec), y(a.max), x(b.sec), y(b.max), peak)
            c.drawLine(x(a.sec), y(a.avg), x(b.sec), y(b.avg), avgLine)
        }
        c.drawText("0:00", left, bottom + 14f, text)
        c.drawText(duration(total), right - 24f, bottom + 14f, text)

        // Spektrum: słupki = średnia, kreski = maksimum.
        c.drawText("Spektrum [dB, bez korekcji]  (słupek: średnia, kreska: maksimum)", 40f, 378f, bold)
        val sTop = 388f
        val sBottom = 530f
        fun sy(v: Double) = sBottom - (v / 120).toFloat().coerceIn(0f, 1f) * (sBottom - sTop)
        for (v in 0..120 step 20) {
            c.drawLine(left, sy(v.toDouble()), right, sy(v.toDouble()), line)
            c.drawText("$v", 40f, sy(v.toDouble()) + 3f, text)
        }
        val w = (right - left) / r.bandHz.size
        for (i in r.bandHz.indices) {
            val bx = left + i * w
            if (!r.bandAvg[i].isNaN()) c.drawRect(bx + 1f, sy(r.bandAvg[i]), bx + w - 1f, sBottom, fill)
            if (!r.bandMax[i].isNaN()) c.drawLine(bx + 1f, sy(r.bandMax[i]), bx + w - 1f, sy(r.bandMax[i]), peak)
        }
        listOf(31.5 to "31", 125.0 to "125", 500.0 to "500", 2000.0 to "2k", 8000.0 to "8k").forEach { (f, label) ->
            c.drawText(label, left + (log10(f / 20) / 3).toFloat() * (right - left) - 6f, sBottom + 14f, text)
        }

        // Tabela wszystkich pasm w dwóch kolumnach.
        val rows = (r.bandHz.size + 1) / 2
        for (col in 0..1) {
            val x0 = 40f + col * 265f
            c.drawText("Pasmo", x0, 570f, bold)
            c.drawText("Średnia", x0 + 85f, 570f, bold)
            c.drawText("Max", x0 + 150f, 570f, bold)
            for (row in 0 until rows) {
                val i = col * rows + row
                if (i >= r.bandHz.size) break
                val ty = 586f + row * 13.5f
                c.drawText(hz(r.bandHz[i]), x0, ty, text)
                c.drawText(num(r.bandAvg[i]).ifEmpty { "–" }, x0 + 85f, ty, text)
                c.drawText(num(r.bandMax[i]).ifEmpty { "–" }, x0 + 150f, ty, text)
            }
        }
        c.drawText("Pomiar orientacyjny wykonany mikrofonem telefonu (nie jest przyrządem wzorcowanym).", 40f, 815f, text)
    }
}
