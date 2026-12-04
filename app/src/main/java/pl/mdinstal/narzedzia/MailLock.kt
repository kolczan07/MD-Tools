package pl.mdinstal.narzedzia

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity

/** Stan blokady Poczty odciskiem palca (tylko w pamięci). */
object MailLock {
    /** Krótkie wyjście z aplikacji (np. otwarcie załącznika) nie blokuje. */
    private const val GRACE_MS = 60_000L

    var unlocked by mutableStateOf(false)
        private set
    private var stoppedAt = 0L

    fun unlock() { unlocked = true }
    fun lock() { unlocked = false }
    fun onStop() { stoppedAt = SystemClock.elapsedRealtime() }
    fun onStart() {
        if (stoppedAt != 0L && SystemClock.elapsedRealtime() - stoppedAt > GRACE_MS) lock()
        stoppedAt = 0L
    }
}

@Composable
fun MailLockOverlay(onBack: () -> Unit) {
    val activity = LocalContext.current as FragmentActivity
    val cs = MaterialTheme.colorScheme
    fun ask() = authenticate(activity, "Poczta", "Potwierdź tożsamość") { ok -> if (ok) MailLock.unlock() }
    LaunchedEffect(Unit) { ask() }
    BackHandler { onBack() }
    Column(
        // Nieprzezroczyste tło i przechwycone dotknięcia: pod spodem nic nie widać i nie da się kliknąć.
        Modifier.fillMaxSize().background(cs.background)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Poczta zablokowana", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = cs.onBackground)
        Button(onClick = { ask() }, modifier = Modifier.padding(top = 16.dp)) { Text("Odblokuj") }
        TextButton(onClick = onBack) { Text("Wróć") }
    }
}
