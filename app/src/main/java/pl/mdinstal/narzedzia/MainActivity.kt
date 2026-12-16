package pl.mdinstal.narzedzia

import android.graphics.Color as AColor
import android.webkit.WebView
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    private var themeMode by mutableStateOf("system")
    private var skin by mutableStateOf("classic")
    private var openMail by mutableStateOf(false)
    private var openTarget by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_MAIL, false)) openMail = true
        intent.getStringExtra(EXTRA_OPEN_SCREEN)?.let { openTarget = it }
    }

    override fun onStart() {
        super.onStart()
        // Przy każdym wejściu do aplikacji: upewnij się, że usługa działa, i od razu sprawdź pocztę (z limitem raz na minutę).
        if (Prefs.mailNotify(this)) MailFast.ensure(this)
        MailLock.onStart()
        // Logowanie do Iglu, dane Asaj i poczta w tle.
        AutoSync.start(this)
    }

    override fun onStop() {
        super.onStop()
        MailLock.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.KITKAT) {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        }
        enableEdgeToEdge()
        themeMode = Prefs.theme(this)
        skin = Prefs.playerSkin(this)
        if (intent?.getBooleanExtra(EXTRA_OPEN_MAIL, false) == true) openMail = true
        intent?.getStringExtra(EXTRA_OPEN_SCREEN)?.let { openTarget = it }
        if (Prefs.mailNotify(this)) MailNotify.schedule(this)
        setContent {
            val dark = when (themeMode) {
                "dark", "oled" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT) { dark }
                )
            }
            AppTheme(dark, oled = themeMode == "oled") {
                App(openMail = openMail, onMailOpened = { openMail = false }, openTarget = openTarget, onTargetOpened = { openTarget = null }, themeMode = themeMode, onTheme = { m ->
                    themeMode = m
                    Prefs.setTheme(this@MainActivity, m)
                }, skin = skin, onSkin = { s ->
                    skin = s
                    Prefs.setPlayerSkin(this@MainActivity, s)
                })
            }
        }
    }
}

@Composable
fun App(openMail: Boolean, onMailOpened: () -> Unit, openTarget: String?, onTargetOpened: () -> Unit, themeMode: String, onTheme: (String) -> Unit, skin: String, onSkin: (String) -> Unit) {
    val stack = remember { mutableStateListOf(Screen.Home) }
    var splash by remember { mutableStateOf(true) }
    val ctx = LocalContext.current
    var autoUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    // Ekran "Pompy ciepła" (lista z Iglutech) jest poza stosem ekranów.
    var pumpsOpen by remember { mutableStateOf(false) }
    // Gdy z listy pomp przechodzimy do Iglutech, po powrocie wracamy na listę.
    var pumpsFromIglu by remember { mutableStateOf(false) }
    // Numer seryjny pompy do otwarcia w Iglutech (po kliknięciu na liście).
    var pendingSerial by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        // Z powiadomienia o poczcie nie robimy pełnej animacji, żeby nie opóźniać otwarcia skrzynki.
        delay(if (openMail || openTarget != null) 300L else 800L)
        splash = false
        // Automatyczne sprawdzenie wydań, najwyżej raz na 6 godzin.
        val now = System.currentTimeMillis()
        if (now - Prefs.lastUpdateCheck(ctx) > 6 * 3600 * 1000L) {
            try {
                val info = withContext(Dispatchers.IO) { Updater.latest() }
                Prefs.setLastUpdateCheck(ctx, now)
                if (info != null && Updater.isNewer(info.version, appVersionName(ctx))) autoUpdate = info
            } catch (e: Exception) { }
        }
    }

    fun go(s: Screen) { stack.add(s) }
    // Po wyjściu z Poczty kolejne wejście znów wymaga odcisku.
    val inMail = Screen.Mail in stack
    LaunchedEffect(inMail) { if (!inMail) MailLock.lock() }
    // Wejście do Iglutech (kafelek i widżet) chroni odcisk palca; samo logowanie dzieje się wcześniej w tle.
    fun openPumps() {
        authenticate(ctx as FragmentActivity, "Iglutech", "Potwierdź tożsamość") { ok ->
            if (ok) pumpsOpen = true
        }
    }
    // Kliknięcie w powiadomienie o poczcie otwiera ekran Poczty.
    LaunchedEffect(openMail, splash) {
        if (openMail && !splash) {
            if (stack.last() != Screen.Mail) stack.add(Screen.Mail)
            onMailOpened()
        }
    }
    // Dotknięcie widżetu otwiera wskazany ekran (lista pomp jest poza stosem).
    LaunchedEffect(openTarget, splash) {
        val t = openTarget
        if (t != null && !splash) {
            val screen = when (t) {
                "lan" -> Screen.Lan
                "wifi" -> Screen.Wifi
                "sadp" -> Screen.Sadp
                "weather" -> Screen.Weather
                "mail" -> Screen.Mail
                else -> null
            }
            if (t == "pumps") {
                if (!pumpsOpen) openPumps()
            } else if (screen != null) {
                pumpsOpen = false
                if (stack.last() != screen) stack.add(screen)
            }
            onTargetOpened()
        }
    }
    fun back() {
        if (stack.size > 1) {
            val leaving = stack.removeAt(stack.lastIndex)
            if (leaving == Screen.Iglutech) {
                pendingSerial = null
                if (pumpsFromIglu) {
                    pumpsFromIglu = false
                    pumpsOpen = true
                }
            }
        }
    }

    BackHandler(enabled = stack.size > 1) { back() }
    BackHandler(enabled = pumpsOpen) { pumpsOpen = false }

    Box(Modifier.fillMaxSize()) {
        // Niewidoczne WebView pod interfejsem: logowanie i synchronizacja Iglu oraz Asaj.
        if (AutoSync.igluRunning && stack.last() != Screen.Iglutech) {
            PumpSyncView(onDone = { AutoSync.igluDone(it) })
        }
        if (AutoSync.asajRunning) {
            AsajSyncView(onDone = { AutoSync.asajDone(it) })
        }

        if (pumpsOpen) {
            PumpsScreen(
                onBack = { pumpsOpen = false },
                onOpenIglutech = {
                    pumpsOpen = false
                    pumpsFromIglu = true
                    pendingSerial = null
                    go(Screen.Iglutech)
                },
                onOpenPump = { serial ->
                    pumpsOpen = false
                    pumpsFromIglu = true
                    pendingSerial = serial
                    go(Screen.Iglutech)
                }
            )
        } else {
            // Ekrany są rozłączne: wyświetlany jest dokładnie jeden naraz.
            when (stack.last()) {
                Screen.Home -> HomeScreen(onOpen = { go(it) }, onOpenPumps = { openPumps() })
                Screen.Music -> MusicHubScreen(onBack = { back() }, onOpen = { go(it) })
                Screen.YtMusic -> YtMusicScreen(onBack = { back() }, onOpenPlayer = { go(Screen.Player) })
                Screen.Radio -> RadioScreen(onBack = { back() }, onOpenPlayer = { go(Screen.Player) })
                Screen.Player -> PlayerScreen(onBack = { back() }, skin = skin)
                Screen.Tools -> ToolsScreen(onBack = { back() }, onOpen = { go(it) })
                Screen.Sound -> SoundScreen(onBack = { back() })
                Screen.Level -> LevelScreen(onBack = { back() })
                Screen.Network -> NetworkScreen(onBack = { back() }, onOpen = { go(it) })
                Screen.Speedtest -> SpeedtestScreen(onBack = { back() })
                Screen.Wifi -> WifiScreen(onBack = { back() })
                Screen.WifiHeatmap -> WifiHeatmapScreen(onBack = { back() })
                Screen.Lan -> LanScreen(onBack = { back() })
                Screen.Ping -> PingScreen(onBack = { back() })
                Screen.CamTest -> CamTestScreen(onBack = { back() })
                Screen.Mail -> Box(Modifier.fillMaxSize()) {
                    MailScreen(onBack = { back() }, onOpenAccounts = { go(Screen.MailAccounts) })
                    // Nakładka, a nie zamiana ekranu: pisana wiadomość nie ginie po zablokowaniu.
                    if (Prefs.mailLock(ctx) && !MailLock.unlocked) MailLockOverlay(onBack = { back() })
                }
                Screen.MailSettings -> MailSettingsScreen(onBack = { back() }, onOpenAccounts = { go(Screen.MailAccounts) })
                Screen.MailAccounts -> MailAccountsScreen(
                    onBack = { back() },
                    onOpenImap = { go(Screen.MailImap) },
                    // Poczta zastępuje ekran kont, żeby „wstecz” wróciło tam, skąd użytkownik przyszedł.
                    onOpenMail = { back(); if (stack.last() != Screen.Mail) go(Screen.Mail) }
                )
                Screen.MailImap -> MailImapScreen(
                    onBack = { back() },
                    onOpenMail = {
                        back()
                        if (stack.last() == Screen.MailAccounts) back()
                        if (stack.last() != Screen.Mail) go(Screen.Mail)
                    }
                )
                Screen.Sadp -> SadpScreen(onBack = { back() })
                Screen.Weather -> WeatherScreen(onBack = { back() })
                Screen.Iglutech -> IglutechScreen(onBack = { back() }, openSerial = pendingSerial)
                Screen.Shortcuts -> ShortcutsScreen(onBack = { back() })
                Screen.Settings -> SettingsScreen(themeMode, onTheme, onBack = { back() }, onOpen = { go(it) })
                Screen.IgluSettings -> IgluSettingsScreen(onBack = { back() })
                Screen.Asaj -> AsajScreen(onBack = { back() }, onOpenSettings = { go(Screen.AsajSettings) })
                Screen.UserSettings -> UserSettingsScreen(onBack = { back() }, onOpen = { go(it) })
                Screen.GoogleSettings -> GoogleSettingsScreen(onBack = { back() })
                Screen.AsajSettings -> AsajSettingsScreen(onBack = { back() })
                Screen.CamSettings -> CamSettingsScreen(onBack = { back() })
                Screen.Theme -> ThemeScreen(themeMode, onTheme, skin, onSkin, onBack = { back() })
                Screen.About -> AboutScreen(onBack = { back() })
                Screen.Schematic -> SchematicScreen(onBack = { back() })
                Screen.Protocol -> ProtocolScreen(onBack = { back() })
            }
        }

        autoUpdate?.let { UpdateDialog(it) { autoUpdate = null } }

        AnimatedVisibility(visible = splash, exit = fadeOut()) {
            BootLogo(if (themeMode == "oled") Color.Black else Color(0xFF0F172A))
        }
    }
}
