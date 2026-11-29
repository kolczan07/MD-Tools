package pl.mdinstal.narzedzia

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

fun themeLabel(mode: String): String = when (mode) {
    "light" -> "Jasny"
    "dark" -> "Ciemny"
    "oled" -> "Ciemny OLED"
    else -> "Systemowy"
}

fun skinLabel(skin: String): String = if (skin == "winamp") "Winamp" else "Klasyczny"

/** Motyw aplikacji (z miniaturami ekranu głównego) i wygląd dużego odtwarzacza. */
@Composable
fun ThemeScreen(
    themeMode: String, onTheme: (String) -> Unit,
    skin: String, onSkin: (String) -> Unit,
    onBack: () -> Unit
) {
    val options = listOf(
        Triple("light", "Jasny", "Zawsze jasny"),
        Triple("dark", "Ciemny", "Granatowe tło"),
        Triple("oled", "Ciemny OLED", "Czarne tło, oszczędza baterię na ekranach OLED"),
        Triple("system", "Systemowy", "Zgodnie z ustawieniami telefonu")
    )
    AppScaffold("Motyw", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SectionTitle("Wygląd aplikacji")
            options.forEach { (key, title, desc) ->
                val selected = themeMode == key
                AppCard(Modifier.fillMaxWidth(), onClick = { onTheme(key) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.width(78.dp).height(140.dp).clip(RoundedCornerShape(12.dp))
                                .border(BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(12.dp))
                        ) {
                            if (key == "system") {
                                Row(Modifier.fillMaxSize()) {
                                    Box(Modifier.weight(1f).fillMaxHeight()) { MiniScreen(LightColors) }
                                    Box(Modifier.weight(1f).fillMaxHeight()) { MiniScreen(DarkColors) }
                                }
                            } else {
                                MiniScreen(when (key) { "light" -> LightColors; "oled" -> OledColors; else -> DarkColors })
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                            SubText(desc)
                        }
                        RadioButton(selected = selected, onClick = { onTheme(key) })
                    }
                }
            }

            SectionTitle("Duży odtwarzacz")
            listOf(
                Triple("classic", "Klasyczny", "Duża okładka i okrągły przycisk odtwarzania"),
                Triple("winamp", "Winamp", "Skórka jak w Winampie 2: wyświetlacz LCD i lista utworów")
            ).forEach { (key, title, desc) ->
                SkinCard(title, desc, skin == key, { onSkin(key) }) {
                    if (key == "winamp") MiniWinamp() else MiniClassic()
                }
            }
            SubText("Skórka dotyczy ekranu „Teraz gra”, który otwiera się z mini-odtwarzacza w Radiu i YT Music.", Modifier.padding(top = 4.dp))
        }
    }
}

/** Uproszczony rysunek ekranu głównego w danej palecie: tło, pasek tytułu i kafelki. */
@Composable
private fun MiniScreen(cs: ColorScheme) {
    Column(Modifier.fillMaxSize().background(cs.background).padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.fillMaxWidth(0.55f).height(7.dp).clip(RoundedCornerShape(3.dp)).background(cs.onBackground))
        repeat(3) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(2) {
                    Box(
                        Modifier.weight(1f).height(26.dp).clip(RoundedCornerShape(5.dp)).background(cs.surface)
                            .border(BorderStroke(0.5.dp, cs.outlineVariant), RoundedCornerShape(5.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.size(width = 14.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(if (it == 0) cs.primary else cs.onSurfaceVariant))
                    }
                }
            }
        }
    }
}

@Composable
private fun SkinCard(title: String, desc: String, selected: Boolean, onClick: () -> Unit, preview: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    AppCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(78.dp).height(140.dp).clip(RoundedCornerShape(12.dp))
                    .border(BorderStroke(if (selected) 2.dp else 1.dp, if (selected) cs.primary else cs.outlineVariant), RoundedCornerShape(12.dp))
            ) { preview() }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(title, fontWeight = FontWeight.Bold, color = cs.onSurface)
                SubText(desc)
            }
            RadioButton(selected = selected, onClick = onClick)
        }
    }
}

@Composable
private fun MiniClassic() {
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF1E3A8A), Color(0xFF0B1220)))).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.fillMaxWidth().height(62.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.12f)))
        Box(Modifier.fillMaxWidth(0.7f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White))
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.2f)))
        Box(Modifier.size(24.dp).clip(CircleShape).background(DarkColors.primary))
    }
}

@Composable
private fun MiniWinamp() {
    Column(Modifier.fillMaxSize().background(Color(0xFF232838)).padding(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.fillMaxWidth().height(7.dp).background(Brush.horizontalGradient(listOf(Color(0xFF3E4A78), Color(0xFF1B2140)))))
        Box(Modifier.fillMaxWidth().height(34.dp).background(Color.Black).padding(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom, modifier = Modifier.align(Alignment.BottomEnd).height(22.dp)) {
                listOf(8, 14, 20, 12, 17, 9, 15).forEach { h ->
                    Box(Modifier.width(4.dp).height(h.dp).background(Color(0xFF22E000)))
                }
            }
            Box(Modifier.align(Alignment.TopStart).width(20.dp).height(6.dp).background(Color(0xFF22E000)))
        }
        Box(Modifier.fillMaxWidth().height(5.dp).background(Color(0xFF0B0E18)))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(5) { Box(Modifier.weight(1f).height(9.dp).background(Color(0xFF59627F))) }
        }
        Box(Modifier.fillMaxSize().background(Color.Black).padding(3.dp), contentAlignment = Alignment.TopStart) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(4) { i ->
                    Box(Modifier.fillMaxWidth(if (i == 1) 0.9f else 0.7f).height(4.dp).background(if (i == 1) Color(0xFF0000C6) else Color(0xFF22E000)))
                }
            }
        }
    }
}
