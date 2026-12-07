package pl.mdinstal.narzedzia

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class ToolItem(val icon: String, val title: String, val desc: String, val target: Screen)

private val items = listOf(
    ToolItem("📶", "Sieć", "Speedtest, WiFi, LAN, ping, kamery", Screen.Network),
    ToolItem("🔊", "Sonometr", "Natężenie dźwięku i spektrum", Screen.Sound),
    ToolItem("📐", "Poziomica", "Poziom, pion i spadek", Screen.Level)
)

@Composable
fun ToolsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    AppScaffold("Narzędzia", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { t ->
                        AppCard(Modifier.weight(1f).heightIn(min = 140.dp), onClick = { onOpen(t.target) }) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                Text(t.icon, fontSize = 28.sp)
                                Spacer(Modifier.height(12.dp))
                                Text(t.title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                                Spacer(Modifier.height(6.dp))
                                SubText(t.desc)
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
