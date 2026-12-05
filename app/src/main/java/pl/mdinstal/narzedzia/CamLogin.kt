package pl.mdinstal.narzedzia

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Dane wpisane w oknie, jeszcze niepotwierdzone przez urządzenie. */
internal data class CamLogin(val user: String, val pass: String, val forAll: Boolean) {
    val creds get() = user to pass

    /** Zapis dopiero po udanym logowaniu, żeby nie utrwalać błędnego hasła. */
    fun save(ctx: android.content.Context, ip: String) {
        if (forAll) {
            Prefs.clearCamCredsFor(ctx, ip)
            Prefs.saveCamCreds(ctx, user, pass)
        } else Prefs.saveCamCredsFor(ctx, ip, user, pass)
    }
}

@Composable
internal fun CamLoginDialog(ip: String, failed: Boolean, onDismiss: () -> Unit, onConfirm: (CamLogin) -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var user by remember { mutableStateOf(Prefs.camCredsFor(ctx, ip)?.first ?: Prefs.camUser(ctx)) }
    var pass by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var forAll by remember { mutableStateOf(Prefs.camCreds(ctx) == null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Logowanie: $ip") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SubText(
                    if (failed) "Nie udało się połączyć. Przyczyną może być login lub hasło, ale też kodek albo transport. Każda próba z błędnym hasłem się liczy — po kilku urządzenie blokuje logowanie."
                    else "Jedna próba po zatwierdzeniu. Dane zapiszą się (szyfrowane) dopiero po udanym połączeniu."
                )
                LabeledField("Login:", user, { user = it })
                LabeledField("Hasło:", pass, { pass = it }, password = !show)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = show, onCheckedChange = { show = it })
                    Text("Pokaż hasło", color = cs.onSurface)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = forAll, onCheckedChange = { forAll = it })
                    Text("Domyślne dla wszystkich kamer", color = cs.onSurface)
                }
                if (!forAll) SubText("Zapamiętam tylko dla tego adresu.")
            }
        },
        confirmButton = {
            TextButton(onClick = { if (user.isNotBlank() && pass.isNotEmpty()) onConfirm(CamLogin(user.trim(), pass, forAll)) }) { Text("Połącz") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Anuluj") } }
    )
}
