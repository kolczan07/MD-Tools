package pl.mdinstal.narzedzia

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Jeden zapis parametru wysłany z tego telefonu. */
data class WriteEntry(
    val time: Long,
    val serial: String,
    val keyword: String,
    val value: String,
    /** Pusty = czekamy na odpowiedź serwera, "OK" albo treść błędu. */
    val result: String = "",
    /** Jednorazowa komenda (reset): pompa nie utrzymuje wartości, więc nie ma czego potwierdzać. */
    val command: Boolean = false,
    /** Kiedy aplikacja pierwszy raz zobaczyła tę wartość jako aktualną. */
    val confirmedAt: Long = 0L,
    /** Inna wartość zauważona później (albo inna zadana na serwerze) i kiedy ją zobaczyliśmy. */
    val otherValue: String = "",
    val otherAt: Long = 0L
) {
    val pending: Boolean get() = !command && confirmedAt == 0L && otherAt == 0L
}

/** Czy wartość z pompy odpowiada wysłanej (liczby porównujemy liczbowo). */
fun sameParamValue(a: Any?, b: Any?): Boolean {
    if (a == null || b == null) return false
    val x = a.toString()
    val y = b.toString()
    val nx = x.toDoubleOrNull()
    val ny = y.toDoubleOrNull()
    return if (nx != null && ny != null) Math.abs(nx - ny) < 1e-6 else x.equals(y, ignoreCase = true)
}

/** Po tym czasie inna wartość "zadana" na serwerze oznacza, że ktoś ją zmienił, a nie opóźnienie zapisu. */
private const val SETTLE_MS = 60_000L

/**
 * Dopisuje do wpisów to, co widać w świeżym stanie pompy. Sprawdzany jest tylko najnowszy wpis
 * każdego parametru. [entries] od najnowszego.
 */
fun checkWrites(
    entries: List<WriteEntry>, serial: String,
    current: Map<String, Any?>, desired: Map<String, Any?>, now: Long
): List<WriteEntry> {
    val seen = HashSet<String>()
    return entries.map { e ->
        if (e.serial != serial || !seen.add(e.keyword) || e.command || e.otherAt > 0L) return@map e
        val cur = current[e.keyword]
        val des = desired[e.keyword]
        when {
            e.confirmedAt > 0L ->
                if (cur != null && !sameParamValue(cur, e.value)) e.copy(otherValue = cur.toString(), otherAt = now) else e
            sameParamValue(cur, e.value) -> e.copy(confirmedAt = now)
            des != null && !sameParamValue(des, e.value) && now - e.time > SETTLE_MS ->
                e.copy(otherValue = des.toString(), otherAt = now)
            else -> e
        }
    }
}

private const val KEEP_MS = 24 * 60 * 60 * 1000L

/** Wpis znika 24 h po zmianie; zauważona później inna wartość liczy te 24 h od nowa. */
fun recentWrites(entries: List<WriteEntry>, now: Long): List<WriteEntry> =
    entries.filter { now - maxOf(it.time, it.otherAt) < KEEP_MS }

/** Dziennik w pamięci aplikacji (ostatnie 24 h, najwyżej 300 wpisów). */
object WriteLog {
    private const val PREFS = "iglu_writes"
    private const val KEY = "log"
    private const val MAX = 300

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun all(ctx: Context): List<WriteEntry> = try {
        val a = JSONArray(prefs(ctx).getString(KEY, "[]"))
        val saved = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            WriteEntry(
                o.getLong("t"), o.getString("s"), o.getString("k"), o.getString("v"), o.optString("r"),
                o.optBoolean("c"), o.optLong("ok"), o.optString("ov"), o.optLong("oa")
            )
        }
        recentWrites(saved, System.currentTimeMillis())
    } catch (e: Exception) {
        emptyList()
    }

    private fun save(ctx: Context, list: List<WriteEntry>) {
        val a = JSONArray()
        list.take(MAX).forEach {
            a.put(
                JSONObject().put("t", it.time).put("s", it.serial).put("k", it.keyword).put("v", it.value)
                    .put("r", it.result).put("c", it.command).put("ok", it.confirmedAt)
                    .put("ov", it.otherValue).put("oa", it.otherAt)
            )
        }
        prefs(ctx).edit().putString(KEY, a.toString()).apply()
    }

    fun list(ctx: Context, serial: String): List<WriteEntry> = all(ctx).filter { it.serial == serial }

    fun add(ctx: Context, e: WriteEntry) = save(ctx, listOf(e) + all(ctx))

    fun result(ctx: Context, time: Long, result: String) =
        save(ctx, all(ctx).map { if (it.time == time) it.copy(result = result) else it })

    fun check(ctx: Context, serial: String, current: Map<String, Any?>, desired: Map<String, Any?>) {
        val old = all(ctx)
        val new = checkWrites(old, serial, current, desired, System.currentTimeMillis())
        if (new != old) save(ctx, new)
    }
}

private fun stamp(t: Long) = SimpleDateFormat("dd.MM HH:mm:ss", Locale("pl", "PL")).format(Date(t))

private fun statusText(e: WriteEntry, newer: Boolean): String {
    val server = when (e.result) {
        "" -> "brak odpowiedzi serwera"
        "OK" -> "serwer przyjął"
        else -> "błąd: ${e.result} (serwer mógł mimo to przyjąć)"
    }
    val pump = when {
        e.command -> "komenda jednorazowa"
        e.confirmedAt > 0L -> "potwierdzone ${stamp(e.confirmedAt)}"
        e.otherAt > 0L -> "niepotwierdzone"
        newer -> "zastąpione nowszym zapisem"
        else -> "czeka na pompę"
    }
    val other = if (e.otherAt > 0L) "\nPotem inna wartość: ${e.otherValue} (odczyt ${stamp(e.otherAt)})" else ""
    return "$server · $pump$other"
}

@Composable
fun WriteLogDialog(serial: String, entries: List<WriteEntry>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val seen = HashSet<String>()
    val rows = entries.map { e ->
        val newer = !seen.add(e.keyword)
        Triple("${stamp(e.time)}  ${ParamNames.title(e.keyword)} = ${e.value}", e.keyword, statusText(e, newer))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dziennik zapisów") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                SubText("Zmiany z tego telefonu z ostatnich 24 godzin. Godzina potwierdzenia to chwila odczytu w aplikacji.", Modifier.padding(bottom = 8.dp))
                if (rows.isEmpty()) Text("Brak zapisów dla tej pompy.")
                rows.forEach { (head, key, status) ->
                    Column(Modifier.padding(bottom = 10.dp)) {
                        Text(head, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        SubText("$key · $status")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Zamknij") } },
        dismissButton = {
            TextButton(enabled = rows.isNotEmpty(), onClick = {
                val text = "Dziennik zapisów, pompa $serial\n\n" + rows.joinToString("\n\n") { "${it.first}\n${it.second} · ${it.third}" }
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                ctx.startActivity(Intent.createChooser(send, "Udostępnij dziennik"))
            }) { Text("Udostępnij") }
        }
    )
}
