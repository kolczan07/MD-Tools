package pl.mdinstal.narzedzia

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// ───────────────────────────── POMOCNICZE ─────────────────────────────

/** Odświeża książkę adresową z historii poczty: wysłane (ważniejsze) i odebrane. */
suspend fun refreshMailContacts(ctx: Context, token: String) {
    val me = Prefs.mailAccount(ctx).lowercase()
    val names = HashMap<String, String>()
    val counts = HashMap<String, Int>()
    fun take(h: String, w: Int) {
        for (a in splitAddrs(h)) {
            val e = senderEmail(a)
            if (!e.contains("@") || e == me || e.contains("noreply") || e.contains("no-reply") || e.contains("mailer-daemon")) continue
            counts[e] = (counts[e] ?: 0) + w
            val n = senderName(a)
            if (n.isNotBlank() && !n.contains("@") && names[e].isNullOrEmpty()) names[e] = n
        }
    }
    MailApi.recentHeaders(ctx, token, "SENT", 80, listOf("To", "Cc")).forEach { (to, cc) -> take(to, 3); take(cc, 2) }
    MailApi.recentHeaders(ctx, token, "INBOX", 80, listOf("From")).forEach { (f) -> take(f, 1) }
    Prefs.setMailContacts(ctx, counts.map { (e, c) -> MailContact(e, names[e].orEmpty(), c) })
}

/** Dzieli listę adresów po przecinkach, pomijając przecinki w cudzysłowie. */
internal fun splitAddrs(s: String): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var q = false
    for (ch in s) {
        if (ch == '"') q = !q
        if (ch == ',' && !q) { out.add(cur.toString().trim()); cur.clear() } else cur.append(ch)
    }
    out.add(cur.toString().trim())
    return out.filter { it.isNotEmpty() }
}

private fun replyInit(t: MailThread, myEmail: String, all: Boolean, sig: String): ComposeInit {
    val own = { m: MailMessage -> myEmail.isNotEmpty() && m.from.contains(myEmail, ignoreCase = true) }
    val last = t.messages.lastOrNull { !own(it) } ?: t.messages.last()
    val ref = t.messages.last()
    val to = if (own(last)) last.to else last.replyTo.ifBlank { last.from }
    val toMail = senderEmail(to)
    val cc = if (all) {
        splitAddrs(last.to + "," + last.cc)
            .filter { !(myEmail.isNotEmpty() && it.contains(myEmail, ignoreCase = true)) && senderEmail(it) != toMail }
            .joinToString(", ")
    } else ""
    val subj = if (t.subject.startsWith("re:", ignoreCase = true)) t.subject else "Re: ${t.subject}"
    val junk = Regex("<(?:mailto:|https?://|gg:)[^>]*>")
    val src = (last.text ?: last.snippet).replace("\r", "").replace(junk, "").lines().take(80).joinToString("\n") { "> $it" }
    val quote = "${mailTimeFull(last.time)}, ${senderName(last.from)} napisał(a):\n$src"
    return ComposeInit(
        to = to, cc = cc, subject = subj, body = "", signature = sig.trim(), quote = quote, threadId = t.id,
        inReplyTo = ref.msgIdHeader,
        references = (ref.refs + " " + ref.msgIdHeader).trim()
    )
}

/** Buduje okno pisania z zapisanego szkicu. */
private fun draftInit(t: MailThread, m: MailMessage, atts: List<OutAttachment>): ComposeInit {
    val plain = m.text ?: m.html?.let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString() }.orEmpty()
    val d = splitDraft(plain)
    val refs = m.refs.trim()
    return ComposeInit(
        to = m.to, cc = m.cc, subject = m.subject.ifBlank { t.subject.takeIf { it != "(bez tematu)" }.orEmpty() },
        body = d.body, signature = d.signature, quote = d.quote,
        threadId = t.id, inReplyTo = refs.split(Regex("\\s+")).lastOrNull().orEmpty(), references = refs,
        draftId = m.id, attachments = atts
    )
}

internal fun unescapeHtml(s: String): String =
    s.replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")

/** Sam adres e-mail z nagłówka From, małymi literami. */
internal fun senderEmail(h: String): String =
    (if (h.contains("<")) h.substringAfter("<").substringBefore(">") else h).trim().lowercase()

/** „Imię Nazwisko <adres>” → „Imię Nazwisko” (albo sam adres). */
internal fun senderName(h: String): String {
    if (h.isBlank()) return ""
    val name = h.substringBefore("<").trim().trim('"').trim()
    if (name.isNotEmpty() && h.contains("<")) return name
    return h.substringAfter("<", h).substringBefore(">").trim()
}

internal fun mailTime(t: Long): String {
    if (t <= 0L) return ""
    val now = Calendar.getInstance()
    val c = Calendar.getInstance().apply { timeInMillis = t }
    val sameYear = now.get(Calendar.YEAR) == c.get(Calendar.YEAR)
    val sameDay = sameYear && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)
    val f = when {
        sameDay -> "HH:mm"
        sameYear -> "d MMM"
        else -> "dd.MM.yyyy"
    }
    return SimpleDateFormat(f, Locale("pl", "PL")).format(Date(t))
}

/** Nagłówek grupy na liście: Dzisiaj / Wczoraj / Ostatnie 7 dni / miesiąc (z rokiem, jeśli inny niż bieżący). */
private fun mailGroup(t: Long): String {
    if (t <= 0L) return ""
    fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val days = Math.round((startOfDay(System.currentTimeMillis()) - startOfDay(t)) / 86_400_000.0).toInt()
    return when {
        days <= 0 -> "Dzisiaj"
        days == 1 -> "Wczoraj"
        days <= 7 -> "Ostatnie 7 dni"
        else -> {
            val sameYear = Calendar.getInstance().get(Calendar.YEAR) == Calendar.getInstance().apply { timeInMillis = t }.get(Calendar.YEAR)
            SimpleDateFormat(if (sameYear) "LLLL" else "LLLL yyyy", Locale("pl", "PL")).format(Date(t))
                .replaceFirstChar { it.uppercase() }
        }
    }
}

internal fun mailTimeFull(t: Long): String =
    if (t <= 0L) "" else SimpleDateFormat("d MMM yyyy, HH:mm", Locale("pl", "PL")).format(Date(t))

internal fun sizeText(b: Long): String = when {
    b >= 1_048_576 -> String.format(Locale("pl", "PL"), "%.1f MB", b / 1_048_576.0)
    b >= 1024 -> "${b / 1024} KB"
    else -> "$b B"
}

private val DARK_MEDIA = Regex("@media[^{]*prefers-color-scheme\\s*:\\s*dark[^{]*\\{", RegexOption.IGNORE_CASE)

/** Usuwa bloki @media (prefers-color-scheme: dark) — mail ma być w swoim jasnym wydaniu, które potem odwracamy sami. */
private fun stripDarkMedia(html: String): String {
    var out = html
    while (true) {
        val m = DARK_MEDIA.find(out) ?: return out
        var depth = 1
        var i = m.range.last + 1
        while (i < out.length && depth > 0) {
            if (out[i] == '{') depth++ else if (out[i] == '}') depth--
            i++
        }
        out = out.removeRange(m.range.first, i)
    }
}

internal fun wrapHtml(rawBody: String, dark: Boolean, textColor: Int, isHtml: Boolean): String {
    val body = if (dark && isHtml) stripDarkMedia(rawBody) else rawBody
    // Mail HTML w ciemnym motywie odwracamy filtrem, więc domyślny tekst ma być ciemny (po odwróceniu jasny).
    val col = if (dark && isHtml) "#111111" else String.format("#%06X", textColor and 0xFFFFFF)
    // Ciemny motyw: mail HTML (zwykle czarny tekst na białym) odwracamy filtrem, a obrazy przywracamy.
    val darkFix = if (dark && isHtml)
        "html{filter:invert(1) hue-rotate(180deg)}img,video{filter:invert(1) hue-rotate(180deg)}" else ""
    return "<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<style>a{color:#4a8fe7}summary{list-style:none}summary::-webkit-details-marker{display:none}" +
        "body{font-family:sans-serif;font-size:15px;line-height:1.45;margin:0;padding:0;color:$col;word-wrap:break-word;overflow-wrap:anywhere}" +
        "img{max-width:100%;height:auto}table{max-width:100%}pre{white-space:pre-wrap}$darkFix</style></head><body>$body</body></html>"
}

internal fun escapeText(t: String): String = plainToHtml(t)

internal fun isPdf(a: MailAttachment): Boolean =
    a.mime.equals("application/pdf", ignoreCase = true) || a.name.endsWith(".pdf", ignoreCase = true)

internal fun saveAttachment(ctx: Context, a: MailAttachment, bytes: ByteArray): File {
    val safe = a.name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").ifBlank { "zalacznik" }
    val dir = File(ctx.cacheDir, "mail/${a.messageId}").apply { mkdirs() }
    return File(dir, safe).also { it.writeBytes(bytes) }
}

internal fun openFile(ctx: Context, a: MailAttachment, f: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
    val i = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, a.mime.ifBlank { "*/*" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    ctx.startActivity(Intent.createChooser(i, a.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

// ───────────────────────────── EKRAN ─────────────────────────────

private val FOLDERS = listOf("INBOX" to "Odebrane", "SENT" to "Wysłane", "DRAFT" to "Robocze", "TRASH" to "Kosz")

@Composable
fun MailScreen(onBack: () -> Unit, onOpenAccounts: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf<String?>(null) }
    var accountsVer by remember { mutableIntStateOf(0) }
    val accounts = remember(accountsVer) { MailAccounts.all(ctx) }
    var activeEmail by remember { mutableStateOf(Prefs.mailAccount(ctx)) }
    var accountMenu by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf("INBOX") }
    var query by remember { mutableStateOf("") }
    var onlyUnread by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val rows = remember { mutableStateListOf<MailRow>() }
    var nextToken by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var thread by remember { mutableStateOf<MailThread?>(null) }
    var openingId by remember { mutableStateOf<String?>(null) }
    var needsConnect by remember { mutableStateOf(false) }
    val trusted = remember { mutableStateListOf<String>().apply { addAll(Prefs.trustedSenders(ctx)) } }
    var compose by remember { mutableStateOf<ComposeInit?>(null) }
    var contacts by remember { mutableStateOf(Prefs.mailContacts(ctx)) }
    val selected = remember { mutableStateListOf<String>() }
    var pdfView by remember { mutableStateOf<Pair<String, File>?>(null) }

    /** Wywołanie API z jednym ponowieniem po odświeżeniu wygasłego tokenu. */
    suspend fun <T> api(block: suspend (String) -> T): T = withContext(Dispatchers.IO) {
        val t = token ?: throw IOException(if (MailApi.isImap(ctx)) "Brak połączenia z kontem pocztowym." else "Brak połączenia z Google.")
        try {
            block(t)
        } catch (e: MailUnauthorized) {
            val a = GmailApi.authorize(ctx, Prefs.mailAccount(ctx).ifEmpty { null })
            if (a is DriveAuth.Token) {
                token = a.token
                block(a.token)
            } else {
                throw e
            }
        }
    }

    /** Odświeża licznik nieprzeczytanych (kafelek na ekranie głównym). */
    suspend fun updateUnread() {
        try { Prefs.setMailUnread(ctx, api { t -> MailApi.inboxUnread(ctx, t) }) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { }
    }

    /** Zapytanie Gmaila: filtr nieprzeczytanych (tylko w Odebranych) plus wpisany tekst. */
    fun searchQuery(): String =
        listOfNotNull(if (onlyUnread && folder == "INBOX") "is:unread" else null, query.trim().ifBlank { null }).joinToString(" ")

    fun load(more: Boolean) {
        if (busy) return
        scope.launch {
            busy = true
            status = ""
            try {
                val label = folder
                val q = searchQuery()
                if (!more && rows.isEmpty() && query.isBlank() && !(onlyUnread && label == "INBOX")) {
                    // Pokazujemy od razu ostatnio pobraną listę tego folderu, a świeżą dociągamy w tle.
                    val cache = if (MailApi.isImap(ctx)) ImapApi.cachedList(ctx, label) else MailDiskCache.loadList(ctx, label)
                    if (cache != null) {
                        rows.addAll(cache.first)
                        nextToken = cache.second
                    }
                }
                val (fetched, next) = api { t -> MailApi.list(ctx, t, label, if (more) nextToken else null, query.trim(), onlyUnread && label == "INBOX") }
                if (label == folder && q == searchQuery()) {
                    if (!more) rows.clear()
                    // Wątek może zahaczać o dwie strony listy (IMAP) — nie dublujemy wierszy.
                    rows.addAll(fetched.filter { n -> rows.none { it.id == n.id } })
                    nextToken = next
                    if (!more && MailApi.isImap(ctx)) {
                        // Treść najnowszych wątków pobieramy w tle, żeby otwierały się od razu.
                        val top = rows.take(15).map { it.id }
                        scope.launch(Dispatchers.IO) { try { MailApi.prefetch(ctx, top) } catch (e: Exception) { } }
                    }
                }
                if (label == "INBOX") scope.launch { updateUnread() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Błąd: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                busy = false
            }
        }
    }

    fun onToken(t: String, email: String?) {
        token = t
        needsConnect = false
        activeEmail = Prefs.mailAccount(ctx).ifBlank { email.orEmpty() }
        if (!email.isNullOrBlank() && !MailApi.isImap(ctx)) {
            Prefs.setMailAccount(ctx, email)
            MailAccounts.registerGoogle(ctx, email)
        }
        load(false)
        // Książkę adresową odświeżamy w tle, najwyżej raz na dobę.
        if (Prefs.mailContactsAge(ctx) > 24L * 3600 * 1000) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { refreshMailContacts(ctx, t) }
                    contacts = Prefs.mailContacts(ctx)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { }
            }
        }
    }

    var hintUsed by remember { mutableStateOf("") }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        try {
            val r = Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(
                res.data ?: throw IllegalStateException("brak odpowiedzi z okna zgody")
            )
            val t = r.accessToken
            if (t != null) onToken(t, r.toGoogleSignInAccount()?.email ?: hintUsed) else status = "Nie otrzymano zgody."
        } catch (e: Exception) {
            status = "Anulowano albo błąd zgody: " + (e.message ?: e.javaClass.simpleName)
            needsConnect = true
        }
    }

    fun connect() {
        if (MailApi.isImap(ctx)) {
            // IMAP/SMTP: bez Google — wystarczy, że konto jest skonfigurowane (hasło leży w szyfrowanym magazynie).
            if (Prefs.mailConfigured(ctx)) onToken("imap", Prefs.mailAccount(ctx)) else needsConnect = true
            return
        }
        scope.launch {
            busy = true
            status = ""
            try {
                val hint = Prefs.mailAccount(ctx).ifEmpty { Prefs.googleHint(ctx) }
                hintUsed = hint
                val a = try {
                    GmailApi.authorize(ctx, hint.ifEmpty { null })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (hint.isNotEmpty()) GmailApi.authorize(ctx, null) else throw e
                }
                when (a) {
                    is DriveAuth.Token -> { busy = false; onToken(a.token, a.email ?: hint) }
                    is DriveAuth.NeedsUi -> consent.launch(IntentSenderRequest.Builder(a.intent).build())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Nie udało się połączyć: " + (e.message ?: e.javaClass.simpleName)
                needsConnect = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        File(ctx.cacheDir, "mail").deleteRecursively()
        connect()
    }

    /** Przełącza skrzynkę w miejscu: jedno dotknięcie na liście rozsuwanej i od razu widać pocztę wybranego konta. */
    fun switchTo(a: MailAcct) {
        if (busy || MailAccounts.isActive(ctx, a)) return
        if (!MailAccounts.activate(ctx, a)) {
            status = "Nie udało się odczytać hasła z magazynu kluczy."
            return
        }
        token = null
        thread = null
        rows.clear()
        selected.clear()
        nextToken = null
        folder = "INBOX"
        query = ""
        onlyUnread = false
        status = ""
        needsConnect = false
        contacts = Prefs.mailContacts(ctx)
        activeEmail = a.email
        accountsVer++
        connect()
    }

    fun emptyTrash() {
        scope.launch {
            busy = true
            status = ""
            try {
                api { t -> MailApi.deleteAllTrash(ctx, t) }
                rows.clear()
                nextToken = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Nie udało się opróżnić kosza: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                busy = false
            }
        }
    }

    fun openThread(id: String) {
        scope.launch {
            openingId = id
            try {
                val t = api { tk -> MailApi.getThread(ctx, tk, id) }
                thread = t
                val idx = rows.indexOfFirst { it.id == id }
                if (idx >= 0 && rows[idx].unread) {
                    rows[idx] = rows[idx].copy(unread = false)
                    try { api { tk -> MailApi.markRead(ctx, tk, id) } }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = "Nie udało się oznaczyć jako przeczytane na serwerze: " + (e.message ?: e.javaClass.simpleName) }
                    updateUnread()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Nie udało się otworzyć wiadomości: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                openingId = null
            }
        }
    }

    /** Oznacza zaznaczone wątki jako przeczytane (tylko te, które są nieprzeczytane). */
    fun markSelectedRead() {
        val ids = selected.filter { id -> rows.any { it.id == id && it.unread } }
        selected.clear()
        if (ids.isEmpty()) return
        scope.launch {
            busy = true
            var failed = 0
            ids.forEach { id ->
                try {
                    api { tk -> MailApi.markRead(ctx, tk, id) }
                    val idx = rows.indexOfFirst { it.id == id }
                    if (idx >= 0) rows[idx] = rows[idx].copy(unread = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                }
            }
            if (failed > 0) status = "Nie udało się oznaczyć wiadomości: $failed"
            updateUnread()
            busy = false
        }
    }

    /** Przenosi zaznaczone wątki do kosza. */
    fun trashSelected() {
        val ids = selected.toList()
        selected.clear()
        if (ids.isEmpty()) return
        scope.launch {
            busy = true
            var failed = 0
            ids.forEach { id ->
                try {
                    api { tk -> MailApi.trash(ctx, tk, id) }
                    rows.removeAll { it.id == id }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                }
            }
            if (failed > 0) status = "Nie udało się usunąć wiadomości: $failed"
            updateUnread()
            busy = false
        }
    }

    /** Otwiera szkic w oknie pisania; załączniki są najpierw pobierane, żeby nie zginęły przy zapisie. */
    fun editDraft(t: MailThread, m: MailMessage) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val atts = m.attachments.mapIndexed { i, a ->
                    val bytes = api { tk -> MailApi.attachment(ctx, tk, a.messageId, a.attachmentId) }
                    withContext(Dispatchers.IO) {
                        val dir = File(ctx.cacheDir, "mail/draft/$i").apply { deleteRecursively(); mkdirs() }
                        val f = File(dir, a.name.replace('/', '_'))
                        f.writeBytes(bytes)
                        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                        OutAttachment(uri, a.name, a.mime, bytes.size.toLong())
                    }
                }
                compose = draftInit(t, m, atts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Nie udało się otworzyć szkicu: " + (e.message ?: e.javaClass.simpleName)
                thread = null
            } finally {
                busy = false
            }
        }
    }

    /** Kasuje poprzednią wersję szkicu. Błąd tylko zgłaszamy: nowa wersja jest już zapisana albo wysłana. */
    suspend fun dropOldDraft(init: ComposeInit) {
        val id = init.draftId ?: return
        try {
            api { tk -> MailApi.deleteDraft(ctx, tk, init.threadId.orEmpty(), id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "Nie udało się usunąć starej wersji szkicu: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    val comp = compose
    if (comp != null) {
        MailComposeScreen(
            init = comp,
            contacts = contacts,
            onSend = { d ->
                val info = api { t -> MailApi.send(ctx, t, buildRaw(ctx, d), d.threadId) }
                android.widget.Toast.makeText(ctx, info, android.widget.Toast.LENGTH_LONG).show()
                dropOldDraft(comp)
                // Adresaci wysłanej wiadomości trafiają od razu do podpowiedzi.
                val add = (splitAddrs(d.to.replace(";", ",")) + splitAddrs(d.cc.replace(";", ",")))
                    .map { senderEmail(it) }.filter { it.contains("@") }
                if (add.isNotEmpty()) {
                    val m = Prefs.mailContacts(ctx).associateBy { it.email }.toMutableMap()
                    add.forEach { e -> m[e] = MailContact(e, m[e]?.name.orEmpty(), (m[e]?.count ?: 0) + 3) }
                    Prefs.setMailContacts(ctx, m.values.toList())
                    contacts = Prefs.mailContacts(ctx)
                }
            },
            onSaveDraft = { d ->
                api { t -> MailApi.saveDraft(ctx, t, buildRaw(ctx, d), d.threadId) }
                dropOldDraft(comp)
            },
            onClose = { sent ->
                compose = null
                if (comp.draftId != null) {
                    thread = null
                    load(false)
                } else if (sent) {
                    thread?.let { openThread(it.id) }
                    if (folder == "SENT") load(false)
                } else if (folder == "DRAFT") load(false)
            }
        )
        return
    }

    val pv = pdfView
    if (pv != null) {
        BackHandler { pdfView = null }
        PdfViewerScreen(pv.first, pv.second, onClose = { pdfView = null })
        return
    }

    val cur = thread
    if (cur != null) {
        BackHandler { thread = null }
        MailThreadView(
            thread = cur,
            folder = folder,
            myEmail = Prefs.mailAccount(ctx),
            trusted = trusted,
            onReply = { all -> compose = replyInit(cur, Prefs.mailAccount(ctx), all, Prefs.mailSignature(ctx)) },
            onEditDraft = { m -> editDraft(cur, m) },
            onTrust = { addr ->
                if (addr.isNotEmpty() && addr !in trusted) {
                    trusted.add(addr)
                    Prefs.setTrustedSenders(ctx, trusted.toList())
                }
            },
            onOpenPdf = { name, f -> pdfView = name to f },
            fetchAttachment = { a -> api { tk -> MailApi.attachment(ctx, tk, a.messageId, a.attachmentId) } },
            onTrash = {
                scope.launch {
                    try {
                        api { tk -> MailApi.trash(ctx, tk, cur.id) }
                        rows.removeAll { it.id == cur.id }
                        thread = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = "Nie udało się usunąć: " + (e.message ?: e.javaClass.simpleName)
                    }
                }
            },
            onRestore = {
                scope.launch {
                    try {
                        api { tk -> MailApi.untrash(ctx, tk, cur.id) }
                        rows.removeAll { it.id == cur.id }
                        thread = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = "Nie udało się przywrócić: " + (e.message ?: e.javaClass.simpleName)
                    }
                }
            },
            onBack = { thread = null }
        )
        return
    }

    val selecting = selected.isNotEmpty()
    if (selecting) BackHandler { selected.clear() }
    AppScaffold(
        if (selecting) "Zaznaczono: ${selected.size}" else "Poczta",
        { if (selecting) selected.clear() else onBack() },
        onRefresh = { if (token != null && !selecting) load(false) },
        refreshing = busy,
        actions = {
            if (selecting) {
                TextButton(onClick = {
                    selected.clear()
                    selected.addAll(rows.map { it.id })
                }) { Text("Wszystkie") }
                IconButton(enabled = !busy, onClick = { markSelectedRead() }) {
                    Icon(Icons.Filled.Check, contentDescription = "Oznacz jako przeczytane")
                }
                if (folder != "TRASH") {
                    IconButton(enabled = !busy, onClick = { trashSelected() }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Usuń")
                    }
                }
            } else {
                IconButton(enabled = token != null && !busy, onClick = { load(false) }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Odśwież")
                }
            }
        }
    ) { pad ->
        Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FOLDERS.forEach { (id, name) ->
                    val unreadN = if (id == "INBOX") Prefs.mailUnread(ctx) else 0
                    FolderTab(if (unreadN > 0) "$name  $unreadN" else name, folder == id) {
                        if (folder != id && token != null) {
                            folder = id
                            selected.clear()
                            rows.clear()
                            nextToken = null
                            load(false)
                        }
                    }
                }
            }
            // Kafelek skrzynki: dotknięcie rozsuwa listę kont, wybór od razu otwiera tę skrzynkę.
            Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                val tileShape = RoundedCornerShape(14.dp)
                Row(
                    Modifier.fillMaxWidth().clip(tileShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, tileShape)
                        .clickable { accountMenu = true }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Skrzynka", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            activeEmail.ifBlank { "Wybierz konto" },
                            fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text("▾", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }, modifier = Modifier.fillMaxWidth(0.92f)) {
                    accounts.forEach { a ->
                        val isActive = MailAccounts.isActive(ctx, a)
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text((if (isActive) "✓ " else "") + a.email, fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal)
                                    Text(MailAccounts.describe(a), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            onClick = { accountMenu = false; switchTo(a) }
                        )
                    }
                    DropdownMenuItem(text = { Text("+ Dodaj konto") }, onClick = { accountMenu = false; onOpenAccounts() })
                }
            }
            if (token != null) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SearchField(query, { query = it }, "Szukaj", Modifier.weight(1f), onSearch = { load(false) })
                    if (folder == "INBOX") {
                        FilterChipSmall("Nieprzeczytane", onlyUnread) {
                            onlyUnread = !onlyUnread
                            selected.clear()
                            rows.clear()
                            nextToken = null
                            load(false)
                        }
                    }
                }
            }
            if (folder == "TRASH" && rows.isNotEmpty() && query.isBlank()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !busy, onClick = { confirmEmpty = true }) {
                        Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(6.dp))
                        Text("Opróżnij kosz", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (needsConnect) {
                if (MailApi.isImap(ctx)) {
                    SubText(
                        "To konto pocztowe nie jest jeszcze w pełni skonfigurowane (brakuje serwerów albo hasła).",
                        Modifier.padding(top = 16.dp)
                    )
                    Button(enabled = !busy, onClick = onOpenAccounts, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Text("Konta pocztowe")
                    }
                } else {
                    SubText(
                        "Poczta wymaga zgody na dostęp do Gmaila na koncie firmowym. Użyj konta w domenie firmy.",
                        Modifier.padding(top = 16.dp)
                    )
                    Button(enabled = !busy, onClick = { connect() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Text("Połącz z Gmailem")
                    }
                    OutlinedButton(enabled = !busy, onClick = onOpenAccounts, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text("Inne konto pocztowe (IMAP)")
                    }
                }
            }
            if (status.isNotEmpty()) {
                Text(status, modifier = Modifier.padding(top = 8.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }
            if (busy && rows.isEmpty()) SubText("Wczytywanie…", Modifier.padding(top = 16.dp))
            if (!busy && !needsConnect && status.isEmpty() && rows.isEmpty() && token != null) {
                SubText(if (searchQuery().isNotEmpty()) "Brak wyników." else "Brak wiadomości w tym folderze.", Modifier.padding(top = 16.dp))
            }
            val sheetShape = RoundedCornerShape(16.dp)
            LazyColumn(
                Modifier.weight(1f).padding(top = 8.dp).clip(sheetShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, sheetShape)
            ) {
                rows.forEachIndexed { idx, r ->
                    val label = mailGroup(r.time)
                    if (label.isNotEmpty() && label != rows.getOrNull(idx - 1)?.let { mailGroup(it.time) }) {
                        item(key = "h$idx") {
                            Text(
                                label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
                            )
                        }
                    }
                    item(key = r.id) {
                        MailRowCard(
                            r,
                            loading = openingId == r.id,
                            selected = r.id in selected,
                            onClick = {
                                if (selecting) {
                                    if (r.id in selected) selected.remove(r.id) else selected.add(r.id)
                                } else if (openingId == null) openThread(r.id)
                            },
                            onLongClick = { if (r.id !in selected) selected.add(r.id) }
                        )
                    }
                }
                if (nextToken != null) {
                    item {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { load(true) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                        ) { Text(if (busy) "Wczytywanie…" else "Wczytaj starsze") }
                    }
                }
                // Miejsce pod przyciskiem „Napisz”, żeby nie zasłaniał ostatniej wiadomości.
                item { Spacer(Modifier.size(88.dp)) }
            }
        }
        if (token != null) {
            ExtendedFloatingActionButton(
                onClick = { compose = ComposeInit(signature = Prefs.mailSignature(ctx).trim()) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.align(Alignment.BottomEnd).padding(pad).padding(16.dp)
            ) {
                Icon(Icons.Filled.Edit, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Napisz", fontWeight = FontWeight.Bold)
            }
        }
        }
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Opróżnić kosz?") },
            text = { Text("Wszystkie wiadomości z kosza zostaną usunięte na stałe. Tego nie da się cofnąć.") },
            confirmButton = { TextButton(onClick = { confirmEmpty = false; emptyTrash() }) { Text("Usuń na stałe") } },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text("Anuluj") } }
        )
    }
}

/** Zakładka folderu: zwykły tekst, aktywna z delikatnym kolorowym tłem. */
@Composable
private fun FolderTab(text: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            text,
            fontSize = 14.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) cs.primary else cs.onSurfaceVariant
        )
    }
}

/** Mały filtr przy wyszukiwarce (np. „Nieprzeczytane”). */
@Composable
private fun FilterChipSmall(text: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(1.dp, if (selected) cs.primary else cs.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text,
            fontSize = 12.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) cs.primary else cs.onSurfaceVariant
        )
    }
}

@Composable
private fun PillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) cs.primary else cs.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            text,
            fontSize = 14.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) cs.onPrimary else cs.onSurfaceVariant
        )
    }
}

private val AVATAR_COLORS = listOf(0xFF2563EB, 0xFF0D9488, 0xFFD97706, 0xFFDB2777, 0xFF7C3AED, 0xFF16A34A).map { Color(it) }

private fun avatarColor(s: String): Color = AVATAR_COLORS[(s.lowercase().hashCode() and 0x7fffffff) % AVATAR_COLORS.size]

@Composable
private fun MailRowCard(r: MailRow, loading: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ac = avatarColor(r.who)
    val dark = cs.background.luminance() < 0.5f
    val readWeight = if (dark) FontWeight.SemiBold else FontWeight.Bold
    val unreadWeight = FontWeight.ExtraBold
    AppCard(Modifier.fillMaxWidth(), onClick = onClick, onLongClick = onLongClick, flat = true) {
        Row(
            Modifier.background(if (selected) cs.primary.copy(alpha = 0.14f) else Color.Transparent)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(Modifier.size(38.dp)) {
                Box(
                    Modifier.fillMaxSize().clip(CircleShape).background(if (selected) cs.primary else ac.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(Icons.Filled.Check, contentDescription = "Zaznaczono", tint = cs.onPrimary, modifier = Modifier.size(22.dp))
                    } else {
                        Text(
                            r.who.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?",
                            fontWeight = FontWeight.Bold,
                            color = ac
                        )
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        r.who.ifBlank { "—" },
                        modifier = Modifier.weight(1f),
                        fontWeight = if (r.unread) unreadWeight else readWeight,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = cs.onSurface
                    )
                    if (r.hasAtt) {
                        Icon(Icons.Filled.AttachFile, contentDescription = "Załącznik", tint = cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    if (r.count > 1) SubText("${r.count}  ")
                    Text(
                        if (loading) "…" else mailTime(r.time),
                        fontSize = 12.sp,
                        fontWeight = if (r.unread) FontWeight.Bold else FontWeight.Normal,
                        color = if (r.unread) cs.primary else cs.onSurfaceVariant
                    )
                }
                Text(
                    r.subject,
                    fontWeight = if (r.unread) unreadWeight else readWeight,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = cs.onSurface
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        r.snippet,
                        modifier = Modifier.weight(1f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = cs.onSurfaceVariant
                    )
                    if (r.unread && !selected) {
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.size(9.dp).clip(CircleShape).background(cs.primary))
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(start = 66.dp).height(1.dp).background(cs.outlineVariant))
    }
}
