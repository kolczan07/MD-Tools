package pl.mdinstal.narzedzia

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * [flat] – telefon leży (x, y to pochylenia w stopniach, dodatnie = prawa / górna strona wyżej).
 * Inaczej stoi na krawędzi: [quadrant] 0..3 mówi na której, [edge] to odchyłka od poziomu.
 */
data class LevelReading(val flat: Boolean, val x: Double, val y: Double, val quadrant: Int, val edge: Double)

fun levelReading(gx: Float, gy: Float, gz: Float): LevelReading {
    val g = sqrt((gx * gx + gy * gy + gz * gz).toDouble()).coerceAtLeast(1e-6)
    val deg = 180 / PI
    val roll = atan2(gx.toDouble(), gy.toDouble()) * deg
    val turn = (roll / 90).roundToInt()
    return LevelReading(
        flat = abs(gz) / g > 0.7,
        x = asin((gx / g).coerceIn(-1.0, 1.0)) * deg,
        y = asin((gy / g).coerceIn(-1.0, 1.0)) * deg,
        quadrant = (turn + 4) % 4,
        edge = roll - turn * 90
    )
}

private const val PREFS = "spirit_level"
private const val TOLERANCE = 0.3 // stopnie: w tym zakresie pęcherzyk świeci na zielono
private val OK_GREEN = Color(0xFF2E9E4F)

private fun fmt(v: Double) = String.format(Locale("pl", "PL"), "%.1f°", if (abs(v) < 0.05) 0.0 else v)
private fun slope(v: Double) = String.format(Locale("pl", "PL"), "%.1f%%", abs(tan(v * PI / 180)) * 100)

@Composable
fun LevelScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val prefs = remember { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val sensors = remember { ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    val sensor = remember {
        sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    }
    var reading by remember { mutableStateOf<LevelReading?>(null) }
    var hold by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) } // odświeża po zmianie kalibracji

    // Ekran w pionie na sztywno: czujnik liczy względem obudowy, obracanie ekranu myliłoby kierunki.
    val view = LocalView.current
    DisposableEffect(Unit) {
        val activity = ctx as? Activity
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        view.keepScreenOn = true
        onDispose {
            if (before != null) activity?.requestedOrientation = before
            view.keepScreenOn = false
        }
    }
    DisposableEffect(hold) {
        val v = FloatArray(3)
        var started = false
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                for (i in 0..2) v[i] = if (started) v[i] + 0.15f * (e.values[i] - v[i]) else e.values[i]
                started = true
                reading = levelReading(v[0], v[1], v[2])
            }
            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
        }
        if (!hold && sensor != null) sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensors.unregisterListener(listener) }
    }

    AppScaffold("Poziomica", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (sensor == null) {
                Text("Ten telefon nie ma czujnika przyspieszenia.", color = cs.error)
                return@Column
            }
            val r = reading ?: return@Column
            fun zero(key: String): Double = if (version >= 0) prefs.getFloat(key, 0f).toDouble() else 0.0

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (r.flat) {
                    val x = r.x - zero("x")
                    val y = r.y - zero("y")
                    val ok = hypot(x, y) <= TOLERANCE
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        RoundLevel(x, y, ok)
                        Text(
                            "X ${fmt(x)}   Y ${fmt(y)}", Modifier.padding(top = 16.dp),
                            fontSize = 30.sp, fontWeight = FontWeight.Bold, color = if (ok) OK_GREEN else cs.onBackground
                        )
                        SubText("Spadek: X ${slope(x)}, Y ${slope(y)}")
                    }
                } else {
                    val a = r.edge - zero("e${r.quadrant}")
                    val ok = abs(a) <= TOLERANCE
                    // Obrót o ćwiartki, żeby napis i libella były poziomo także przy telefonie na boku.
                    Column(
                        Modifier.graphicsLayer { rotationZ = r.quadrant * 90f },
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(fmt(abs(a)), fontSize = 56.sp, fontWeight = FontWeight.Bold, color = if (ok) OK_GREEN else cs.onBackground)
                        SubText("Spadek ${slope(a)}")
                        TubeLevel(a, ok)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { hold = !hold }, modifier = Modifier.weight(1f)) { Text(if (hold) "Wznów" else "Zatrzymaj") }
                OutlinedButton(
                    onClick = {
                        val e = prefs.edit()
                        if (r.flat) e.putFloat("x", r.x.toFloat()).putFloat("y", r.y.toFloat())
                        else e.putFloat("e${r.quadrant}", r.edge.toFloat())
                        e.apply()
                        version++
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Zeruj tutaj") }
                OutlinedButton(onClick = { prefs.edit().clear().apply(); version++ }) { Text("Reset") }
            }
            SubText("Połóż telefon płasko albo przyłóż krawędzią. „Zeruj tutaj” ustawia obecne położenie jako 0° (kalibracja lub pomiar względny).")
        }
    }
}

@Composable
private fun RoundLevel(x: Double, y: Double, ok: Boolean) {
    val line = MaterialTheme.colorScheme.outline
    val bubble = if (ok) OK_GREEN else MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(260.dp)) {
        val radius = size.minDimension / 2 - 2.dp.toPx()
        val bubbleR = 24.dp.toPx()
        drawCircle(line, radius, style = Stroke(2.dp.toPx()))
        drawCircle(line, bubbleR + 4.dp.toPx(), style = Stroke(2.dp.toPx()))
        drawLine(line, Offset(center.x - radius, center.y), Offset(center.x + radius, center.y), 1f)
        drawLine(line, Offset(center.x, center.y - radius), Offset(center.x, center.y + radius), 1f)
        // Pełne wychylenie = 10°; pęcherzyk ucieka w stronę wyższej krawędzi.
        var dx = (x / 10).toFloat()
        var dy = (-y / 10).toFloat()
        val len = hypot(dx, dy)
        if (len > 1f) { dx /= len; dy /= len }
        val travel = radius - bubbleR
        drawCircle(bubble, bubbleR, Offset(center.x + dx * travel, center.y + dy * travel))
    }
}

@Composable
private fun TubeLevel(angle: Double, ok: Boolean) {
    val line = MaterialTheme.colorScheme.outline
    val bubble = if (ok) OK_GREEN else MaterialTheme.colorScheme.primary
    Canvas(Modifier.padding(top = 20.dp).width(300.dp).height(56.dp)) {
        val r = size.height / 2
        drawRoundRect(line, cornerRadius = CornerRadius(r), style = Stroke(2.dp.toPx()))
        val bubbleR = r - 6.dp.toPx()
        listOf(-1, 1).forEach {
            val xx = center.x + it * (bubbleR + 3.dp.toPx())
            drawLine(line, Offset(xx, 4.dp.toPx()), Offset(xx, size.height - 4.dp.toPx()), 2.dp.toPx())
        }
        val travel = size.width / 2 - r
        val dx = (angle / 10).toFloat().coerceIn(-1f, 1f) * travel
        drawCircle(bubble, bubbleR, Offset(center.x + dx, center.y))
    }
}
