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

// ───────────────────────────── WĄTEK (ROZMOWA) ─────────────────────────────

@Composable
internal fun MailThreadView(
    thread: MailThread,
    folder: String,
    myEmail: String,
    trusted: List<String>,
    onReply: (Boolean) -> Unit,
    onEditDraft: (MailMessage) -> Unit,
    onTrust: (String) -> Unit,
    fetchAttachment: suspend (MailAttachment) -> ByteArray,
    onOpenPdf: (String, File) -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }
    var busyAtt by remember { mutableStateOf<String?>(null) }
    // Rozwinięta jest ostatnia wiadomość i nieprzeczytane; reszta zwinięta do jednej linii.
    val expanded = remember(thread.id) {
        mutableStateMapOf<String, Boolean>().apply {
            thread.messages.forEachIndexed { i, m -> put(m.id, i == thread.messages.lastIndex || m.unread) }
        }
    }
    val images = remember(thread.id) { mutableStateMapOf<String, Boolean>() }

    AppScaffold(
        thread.subject,
        onBack,
        actions = {
            if (folder == "TRASH") {
                TextButton(onClick = onRestore) { Text("Przywróć") }
            } else {
                IconButton(onClick = { confirm = true }) { Icon(Icons.Filled.Delete, contentDescription = "Usuń") }
            }
        }
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                thread.subject,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            thread.messages.forEach { m ->
                val own = myEmail.isNotEmpty() && m.from.contains(myEmail, ignoreCase = true)
                val open = expanded[m.id] == true
                val cs = MaterialTheme.colorScheme
                val shape = RoundedCornerShape(16.dp)
                Column(
                    Modifier.fillMaxWidth()
                        .clip(shape)
                        .background(if (own) cs.primary.copy(alpha = 0.08f) else cs.surface)
                        .border(1.dp, cs.outlineVariant, shape)
                        .clickable { expanded[m.id] = !open }
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(36.dp).clip(CircleShape).background(cs.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                senderName(m.from).firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                                fontWeight = FontWeight.Bold,
                                color = cs.primary
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (own) "Ty" else senderName(m.from).ifBlank { "—" },
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (open) {
                                Text(
                                    "Do: " + splitAddrs(m.to).joinToString(", ") { senderName(it) }.ifBlank { "—" },
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = cs.onSurfaceVariant
                                )
                            } else SubText(m.snippet.take(80))
                        }
                        SubText(if (open) mailTimeFull(m.time).replace(" ${Calendar.getInstance().get(Calendar.YEAR)},", ",") else mailTime(m.time))
                    }
                    if (open) {
                        Spacer(Modifier.size(10.dp))
                        val showImages = images[m.id] == true || senderEmail(m.from) in trusted
                        val html = m.html
                        val body = when {
                            html != null -> html
                            m.text != null -> escapeText(m.text)
                            else -> escapeText(m.snippet)
                        }
                        MailBody(
                            wrapHtml(
                                body,
                                dark = cs.background.luminance() < 0.5f,
                                textColor = cs.onSurface.toArgb(),
                                isHtml = html != null
                            ),
                            showImages
                        )
                        if (html != null && !showImages && html.contains("<img", ignoreCase = true)) {
                            Row {
                                TextButton(onClick = { images[m.id] = true }) { Text("Pokaż obrazy") }
                                if (!own) TextButton(onClick = { onTrust(senderEmail(m.from)) }) { Text("Ufaj nadawcy") }
                            }
                        }
                        if (folder == "DRAFT" && (m.draft || m.id.startsWith("DRAFT|"))) {
                            Button(onClick = { onEditDraft(m) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Edytuj szkic") }
                        }
                        m.attachments.forEach { a ->
                            val key = a.messageId + a.attachmentId
                            OutlinedButton(
                                enabled = busyAtt == null,
                                onClick = {
                                    scope.launch {
                                        busyAtt = key
                                        info = ""
                                        try {
                                            val bytes = withContext(Dispatchers.IO) { fetchAttachment(a) }
                                            val f = withContext(Dispatchers.IO) { saveAttachment(ctx, a, bytes) }
                                            if (isPdf(a)) onOpenPdf(a.name, f) else openFile(ctx, a, f)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: android.content.ActivityNotFoundException) {
                                            info = "Brak aplikacji do otwarcia tego typu pliku."
                                        } catch (e: Exception) {
                                            info = "Nie udało się pobrać załącznika: " + (e.message ?: e.javaClass.simpleName)
                                        } finally {
                                            busyAtt = null
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                            ) {
                                Text(
                                    (if (busyAtt == key) "Pobieranie… " else "📎 ") + a.name + "  (" + sizeText(a.size) + ")",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
            if (info.isNotEmpty()) Text(info, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            if (folder != "TRASH" && folder != "DRAFT") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onReply(false) }, modifier = Modifier.weight(1f)) { Text("Odpowiedz") }
                    OutlinedButton(onClick = { onReply(true) }, modifier = Modifier.weight(1f)) { Text("Wszystkim") }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Przenieść rozmowę do kosza?") },
            text = { Text(if (MailApi.isImap(LocalContext.current)) "Wiadomości trafią do kosza. Usuniesz je na stałe, opróżniając kosz." else "Wiadomości zostaną w koszu przez 30 dni, potem Gmail usunie je na stałe.") },
            confirmButton = { TextButton(onClick = { confirm = false; onTrash() }) { Text("Usuń") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Anuluj") } }
        )
    }
}

@Composable
private fun MailBody(html: String, showImages: Boolean) {
    val ctx = LocalContext.current
    AndroidView(
        factory = { c ->
            WebView(c).apply {
                settings.javaScriptEnabled = false
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    @Suppress("DEPRECATION")
                    settings.forceDark = android.webkit.WebSettings.FORCE_DARK_OFF
                }
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                setBackgroundColor(0)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        try {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(request.url.toString())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (e: Exception) { }
                        return true
                    }
                }
            }
        },
        update = { w ->
            w.settings.blockNetworkImage = !showImages
            if (w.tag != html) {
                w.tag = html
                w.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
}
