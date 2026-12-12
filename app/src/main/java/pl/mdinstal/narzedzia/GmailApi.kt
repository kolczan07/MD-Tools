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

// ───────────────────────────── MODEL ─────────────────────────────

data class MailRow(
    val id: String,
    val who: String,
    val subject: String,
    val snippet: String,
    val time: Long,
    val unread: Boolean,
    val count: Int,
    val hasAtt: Boolean = false
)

data class MailAttachment(val messageId: String, val attachmentId: String, val name: String, val mime: String, val size: Long)

data class MailMessage(
    val id: String,
    val from: String,
    val to: String,
    val time: Long,
    val html: String?,
    val text: String?,
    val attachments: List<MailAttachment>,
    val unread: Boolean,
    val snippet: String,
    val cc: String = "",
    val replyTo: String = "",
    val msgIdHeader: String = "",
    val refs: String = "",
    /** Szkic (Gmail: etykieta DRAFT, IMAP: folder Robocze). */
    val draft: Boolean = false,
    val subject: String = ""
)

data class MailThread(val id: String, val subject: String, val messages: List<MailMessage>)

class MailNew(val row: MailRow, val fromEmail: String)

/** Token Gmail wygasł (HTTP 401) — trzeba poprosić Google o nowy. */
class MailUnauthorized : IOException("Token Gmail wygasł")

// ───────────────────────────── GMAIL API ─────────────────────────────

private suspend fun <T> com.google.android.gms.tasks.Task<T>.awaitMail(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
}

object GmailApi {
    /** Pełny dostęp do Gmaila: tylko on pozwala trwale usuwać wiadomości (opróżnianie kosza). Obejmuje też gmail.modify. */
    const val SCOPE = "https://mail.google.com/"
    private const val API = "https://gmail.googleapis.com/gmail/v1/users/me"
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    /** Prosi Google o token do Gmaila. Przy pierwszym razie zwraca ekran zgody (NeedsUi). */
    suspend fun authorize(ctx: Context, account: String?): DriveAuth {
        val b = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))
        if (!account.isNullOrBlank()) b.setAccount(Account(account, "com.google"))
        val r = Identity.getAuthorizationClient(ctx).authorize(b.build()).awaitMail()
        val pi: PendingIntent? = r.pendingIntent
        return if (r.hasResolution() && pi != null) {
            DriveAuth.NeedsUi(pi)
        } else {
            val t = r.accessToken ?: throw IOException("Google nie zwrócił tokenu dostępu.")
            DriveAuth.Token(t, r.toGoogleSignInAccount()?.email)
        }
    }

    private fun errText(body: String): String = try {
        JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
    } catch (e: Exception) {
        ""
    }

    /** Limit Gmaila to 250 jednostek na SEKUNDĘ na użytkownika — trzymamy się niżej, żeby nie dostać HTTP 403 (quota exceeded). */
    private const val BUDGET = 150
    private const val WINDOW_MS = 1_000L
    private val spent = ArrayDeque<Pair<Long, Int>>()

    private fun cost(method: String, path: String): Int = when {
        path.endsWith("/profile") || path.contains("/labels/") -> 1
        path.endsWith("/history") -> 2
        path.endsWith("/messages/send") -> 100
        path.endsWith("/batchDelete") -> 50
        path.contains("/threads") -> 10
        path.endsWith("/drafts") && method == "POST" -> 10
        method == "DELETE" -> 10
        else -> 5
    }

    /** Czeka, aż w oknie ostatniej sekundy zmieści się zapytanie o podanym koszcie. */
    private fun throttle(units: Int) {
        while (true) {
            var wait = 0L
            synchronized(spent) {
                val now = System.currentTimeMillis()
                while (spent.isNotEmpty() && now - spent.first().first > WINDOW_MS) spent.removeFirst()
                if (spent.isEmpty() || spent.sumOf { it.second } + units <= BUDGET) {
                    spent.addLast(now to units)
                    return
                }
                wait = WINDOW_MS - (now - spent.first().first) + 20L
            }
            Thread.sleep(wait.coerceIn(20L, WINDOW_MS))
        }
    }

    private fun exec(token: String, b: Request.Builder): String {
        val req = b.header("Authorization", "Bearer $token").build()
        var attempt = 0
        while (true) {
            throttle(cost(req.method, req.url.encodedPath))
            var retryMs = -1L
            http.newCall(req).execute().use { r ->
                val body = r.body?.string() ?: ""
                if (r.code == 401) throw MailUnauthorized()
                val limited = r.code == 429 ||
                    (r.code == 403 && (body.contains("quota", true) || body.contains("rateLimit", true)))
                if (limited && attempt < 4) {
                    val ra = (r.header("Retry-After")?.toLongOrNull() ?: 0L) * 1000L
                    retryMs = maxOf(ra, 5_000L * (attempt + 1))
                } else {
                    if (!r.isSuccessful) throw IOException("Gmail (HTTP ${r.code}) ${errText(body)}".trim())
                    return body
                }
            }
            attempt++
            Thread.sleep(retryMs)
        }
    }

    /** Ostatnio widziany historyId wątku z listy (id wątku → historyId) oraz gotowe wiersze (etykieta:id → historyId + wiersz). */
    private val threadHistory = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val rowCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, MailRow>>()

    fun listThreads(token: String, label: String, pageToken: String?, query: String = ""): Pair<List<String>, String?> {
        val u = "$API/threads".toHttpUrl().newBuilder()
            .addQueryParameter("maxResults", "20")
            .addQueryParameter("labelIds", label)
        if (query.isNotBlank()) u.addQueryParameter("q", query)
        if (label == "TRASH") u.addQueryParameter("includeSpamTrash", "true")
        if (!pageToken.isNullOrEmpty()) u.addQueryParameter("pageToken", pageToken)
        val j = JSONObject(exec(token, Request.Builder().url(u.build())))
        val arr = j.optJSONArray("threads") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val t = arr.getJSONObject(i)
            val h = t.optString("historyId")
            if (h.isNotEmpty()) threadHistory[t.getString("id")] = h
        }
        val ids = (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }
        return ids to j.optString("nextPageToken").ifEmpty { null }
    }

    /** Nagłówki zapisane surowym UTF-8 (np. nazwa kontaktu w „To”) Gmail oddaje jako Windows-1252 („MaÅ‚gorzata”) — naprawiamy. */
    private fun fixMojibake(s: String): String {
        if (s.none { it == 'Å' || it == 'Ä' || it == 'Ã' }) return s
        return try {
            val fixed = String(s.toByteArray(charset("windows-1252")), Charsets.UTF_8)
            if (fixed.contains('\uFFFD')) s else fixed
        } catch (e: Exception) {
            s
        }
    }

    private fun header(payload: JSONObject?, name: String): String {
        val hs = payload?.optJSONArray("headers") ?: return ""
        for (i in 0 until hs.length()) {
            val h = hs.getJSONObject(i)
            if (h.optString("name").equals(name, ignoreCase = true)) return fixMojibake(h.optString("value"))
        }
        return ""
    }

    private fun labelsOf(m: JSONObject): Set<String> {
        val a = m.optJSONArray("labelIds") ?: return emptySet()
        return (0 until a.length()).map { a.getString(it) }.toSet()
    }

    /** Skrót wątku do listy (nagłówki From/To/Subject, bez treści). */
    fun threadRow(token: String, id: String, label: String): MailRow {
        val u = "$API/threads/$id".toHttpUrl().newBuilder()
            .addQueryParameter("format", "metadata")
            .addQueryParameter("metadataHeaders", "From")
            .addQueryParameter("metadataHeaders", "To")
            .addQueryParameter("metadataHeaders", "Subject")
            .build()
        val j = JSONObject(exec(token, Request.Builder().url(u)))
        val ms = j.optJSONArray("messages") ?: JSONArray()
        if (ms.length() == 0) return MailRow(id, "", "(pusty wątek)", "", 0L, false, 0)
        val first = ms.getJSONObject(0)
        val last = ms.getJSONObject(ms.length() - 1)
        val outgoing = label == "SENT" || label == "DRAFT"
        val who = senderName(header(last.optJSONObject("payload"), if (outgoing) "To" else "From"))
        val subject = header(first.optJSONObject("payload"), "Subject").ifBlank { "(bez tematu)" }
        val unread = (0 until ms.length()).any { "UNREAD" in labelsOf(ms.getJSONObject(it)) }
        // W formacie metadata nie ma części, ale typ główny multipart/mixed oznacza załączniki.
        val hasAtt = (0 until ms.length()).any {
            ms.getJSONObject(it).optJSONObject("payload")?.optString("mimeType").orEmpty().startsWith("multipart/mixed")
        }
        return MailRow(
            id = id,
            who = who,
            subject = subject,
            snippet = unescapeHtml(last.optString("snippet")),
            time = last.optString("internalDate").toLongOrNull() ?: 0L,
            unread = unread,
            count = ms.length(),
            hasAtt = hasAtt
        )
    }

    suspend fun rows(token: String, ids: List<String>, label: String): List<MailRow> = coroutineScope {
        val sem = Semaphore(3)
        ids.map { id ->
            async(Dispatchers.IO) {
                val key = "$label:$id"
                val hist = threadHistory[id]
                val cached = rowCache[key]
                if (hist != null && cached != null && cached.first == hist) {
                    cached.second
                } else {
                    sem.withPermit { threadRow(token, id, label) }.also { if (hist != null) rowCache[key] = hist to it }
                }
            }
        }.awaitAll()
    }

    private class Parsed {
        var html: String? = null
        var text: String? = null
        val atts = ArrayList<MailAttachment>()
        val inline = HashMap<String, InlineImg>()
    }

    private class InlineImg(val attId: String, val mime: String, val size: Long)

    private fun decode(data: String, contentType: String): String {
        val bytes = Base64.decode(data, Base64.URL_SAFE)
        val utf = String(bytes, Charsets.UTF_8)
        if (!utf.contains('�')) return utf
        // Część wiadomości nie jest w UTF-8 (np. ISO-8859-2) — bierzemy kodowanie z nagłówka części.
        val cs = Regex("charset=\"?([\\w\\-]+)\"?", RegexOption.IGNORE_CASE).find(contentType)?.groupValues?.get(1)
        return try {
            if (cs != null) String(bytes, charset(cs)) else utf
        } catch (e: Exception) {
            utf
        }
    }

    private fun walk(p: JSONObject, msgId: String, out: Parsed) {
        val mime = p.optString("mimeType")
        val body = p.optJSONObject("body")
        val filename = p.optString("filename")
        val attId = body?.optString("attachmentId").orEmpty()
        val cid = header(p, "Content-ID").trim().removePrefix("<").removeSuffix(">")
        if (cid.isNotEmpty() && attId.isNotEmpty() && mime.startsWith("image/", ignoreCase = true)) {
            out.inline[cid] = InlineImg(attId, mime, body?.optLong("size") ?: 0L)
        }
        if (filename.isNotEmpty() && attId.isNotEmpty()) {
            out.atts.add(MailAttachment(msgId, attId, filename, mime, body?.optLong("size") ?: 0L))
        } else if (body != null && body.has("data")) {
            val ct = header(p, "Content-Type")
            if (mime == "text/html" && out.html == null) out.html = decode(body.getString("data"), ct)
            else if (mime == "text/plain" && out.text == null) out.text = decode(body.getString("data"), ct)
        }
        val parts = p.optJSONArray("parts")
        if (parts != null) for (i in 0 until parts.length()) walk(parts.getJSONObject(i), msgId, out)
    }

    fun getThread(token: String, id: String): MailThread {
        val u = "$API/threads/$id".toHttpUrl().newBuilder().addQueryParameter("format", "full").build()
        val j = JSONObject(exec(token, Request.Builder().url(u)))
        val ms = j.optJSONArray("messages") ?: JSONArray()
        val list = ArrayList<MailMessage>()
        for (i in 0 until ms.length()) {
            val m = ms.getJSONObject(i)
            val payload = m.optJSONObject("payload")
            val parsed = Parsed()
            if (payload != null) walk(payload, m.getString("id"), parsed)
            var htmlOut = parsed.html
            val usedAtt = HashSet<String>()
            if (htmlOut != null && parsed.inline.isNotEmpty() && htmlOut.contains("cid:", ignoreCase = true)) {
                for ((cid, img) in parsed.inline) {
                    if (!htmlOut!!.contains("cid:$cid", ignoreCase = true)) continue
                    usedAtt.add(img.attId)
                    if (img.size > 800_000L) continue
                    val bytes = try { attachment(token, m.getString("id"), img.attId) } catch (e: Exception) { continue }
                    val uri = "data:${img.mime};base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                    htmlOut = htmlOut.replace("cid:$cid", uri, ignoreCase = true)
                }
            }
            list.add(
                MailMessage(
                    id = m.getString("id"),
                    from = header(payload, "From"),
                    to = header(payload, "To"),
                    time = m.optString("internalDate").toLongOrNull() ?: 0L,
                    html = htmlOut,
                    text = parsed.text,
                    attachments = parsed.atts.filterNot { it.attachmentId in usedAtt },
                    unread = "UNREAD" in labelsOf(m),
                    snippet = unescapeHtml(m.optString("snippet")),
                    cc = header(payload, "Cc"),
                    replyTo = header(payload, "Reply-To"),
                    msgIdHeader = header(payload, "Message-ID"),
                    refs = header(payload, "References"),
                    draft = "DRAFT" in labelsOf(m),
                    subject = header(payload, "Subject")
                )
            )
        }
        val subject = if (ms.length() > 0) header(ms.getJSONObject(0).optJSONObject("payload"), "Subject") else ""
        return MailThread(id, subject.ifBlank { "(bez tematu)" }, list)
    }

    fun attachment(token: String, messageId: String, attachmentId: String): ByteArray {
        val j = JSONObject(exec(token, Request.Builder().url("$API/messages/$messageId/attachments/$attachmentId")))
        return Base64.decode(j.getString("data"), Base64.URL_SAFE)
    }

    /** Liczba nieprzeczytanych wątków w Odebranych. */
    fun inboxUnread(token: String): Int =
        JSONObject(exec(token, Request.Builder().url("$API/labels/INBOX"))).optInt("threadsUnread")

    fun profileHistoryId(token: String): String =
        JSONObject(exec(token, Request.Builder().url("$API/profile"))).optString("historyId")

    /** Id nowych wiadomości w Odebranych od podanego punktu historii + nowy punkt odniesienia. */
    fun newInboxMessages(token: String, startHistoryId: String): Pair<List<String>, String> {
        val ids = ArrayList<String>()
        var page: String? = null
        var newest = startHistoryId
        do {
            val u = "$API/history".toHttpUrl().newBuilder()
                .addQueryParameter("startHistoryId", startHistoryId)
                .addQueryParameter("historyTypes", "messageAdded")
                .addQueryParameter("labelId", "INBOX")
                .addQueryParameter("maxResults", "100")
            if (page != null) u.addQueryParameter("pageToken", page)
            val j = JSONObject(exec(token, Request.Builder().url(u.build())))
            val h = j.optJSONArray("history") ?: JSONArray()
            for (i in 0 until h.length()) {
                val added = h.getJSONObject(i).optJSONArray("messagesAdded") ?: continue
                for (k in 0 until added.length()) {
                    val m = added.getJSONObject(k).getJSONObject("message")
                    val labels = labelsOf(m)
                    if ("INBOX" in labels && "UNREAD" in labels) ids.add(m.getString("id"))
                }
            }
            j.optString("historyId").takeIf { it.isNotEmpty() }?.let { newest = it }
            page = j.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return ids to newest
    }

    /** Pojedyncza wiadomość do powiadomienia (nagłówki From/Subject + fragment). */
    fun messageRow(token: String, id: String): MailNew {
        val u = "$API/messages/$id".toHttpUrl().newBuilder()
            .addQueryParameter("format", "metadata")
            .addQueryParameter("metadataHeaders", "From")
            .addQueryParameter("metadataHeaders", "Subject")
            .build()
        val m = JSONObject(exec(token, Request.Builder().url(u)))
        val p = m.optJSONObject("payload")
        val from = header(p, "From")
        val row = MailRow(
            id = m.optString("threadId", id),
            who = senderName(from),
            subject = header(p, "Subject").ifBlank { "(bez tematu)" },
            snippet = unescapeHtml(m.optString("snippet")),
            time = m.optString("internalDate").toLongOrNull() ?: 0L,
            unread = true,
            count = 1
        )
        return MailNew(row, senderEmail(from))
    }

    /** Wartości podanych nagłówków z ostatnich wiadomości w folderze (do podpowiedzi adresatów). */
    suspend fun recentHeaders(token: String, label: String, count: Int, names: List<String>): List<List<String>> = coroutineScope {
        val u = "$API/messages".toHttpUrl().newBuilder()
            .addQueryParameter("labelIds", label)
            .addQueryParameter("maxResults", count.toString())
            .build()
        val arr = JSONObject(exec(token, Request.Builder().url(u))).optJSONArray("messages") ?: JSONArray()
        val ids = (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }
        val sem = Semaphore(3)
        ids.map { id ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val b = "$API/messages/$id".toHttpUrl().newBuilder().addQueryParameter("format", "metadata")
                    names.forEach { b.addQueryParameter("metadataHeaders", it) }
                    val p = JSONObject(exec(token, Request.Builder().url(b.build()))).optJSONObject("payload")
                    names.map { header(p, it) }
                }
            }
        }.awaitAll()
    }

    private fun post(token: String, path: String, body: String) {
        exec(token, Request.Builder().url("$API/$path").post(body.toRequestBody(json)))
    }

    fun markRead(token: String, threadId: String) =
        post(token, "threads/$threadId/modify", "{\"removeLabelIds\":[\"UNREAD\"]}")

    private fun rawBody(raw: String, threadId: String?): String {
        val o = JSONObject().put("raw", raw)
        if (!threadId.isNullOrEmpty()) o.put("threadId", threadId)
        return o.toString()
    }

    fun send(token: String, raw: String, threadId: String?) = post(token, "messages/send", rawBody(raw, threadId))

    fun saveDraft(token: String, raw: String, threadId: String?) =
        post(token, "drafts", JSONObject().put("message", JSONObject(rawBody(raw, threadId))).toString())

    /** Usuwa szkic, którego wiadomość ma id [messageId] (po zapisaniu nowej wersji albo po wysłaniu). */
    fun deleteDraft(token: String, messageId: String) {
        var page: String? = null
        do {
            val u = "$API/drafts".toHttpUrl().newBuilder().addQueryParameter("maxResults", "100")
            if (page != null) u.addQueryParameter("pageToken", page)
            val j = JSONObject(exec(token, Request.Builder().url(u.build())))
            val a = j.optJSONArray("drafts") ?: JSONArray()
            for (i in 0 until a.length()) {
                val d = a.getJSONObject(i)
                if (d.optJSONObject("message")?.optString("id") == messageId) {
                    exec(token, Request.Builder().url("$API/drafts/${d.getString("id")}").delete())
                    return
                }
            }
            page = j.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
    }

    fun trash(token: String, threadId: String) = post(token, "threads/$threadId/trash", "{}")

    fun untrash(token: String, threadId: String) = post(token, "threads/$threadId/untrash", "{}")

    /** Trwale usuwa wszystko z kosza (partiami po 500 wiadomości). Zwraca liczbę usuniętych wiadomości. */
    fun deleteAllTrash(token: String): Int {
        var total = 0
        repeat(40) {
            val u = "$API/messages".toHttpUrl().newBuilder()
                .addQueryParameter("labelIds", "TRASH")
                .addQueryParameter("includeSpamTrash", "true")
                .addQueryParameter("maxResults", "500")
                .build()
            val arr = JSONObject(exec(token, Request.Builder().url(u))).optJSONArray("messages") ?: JSONArray()
            if (arr.length() == 0) return total
            val ids = JSONArray()
            for (i in 0 until arr.length()) ids.put(arr.getJSONObject(i).getString("id"))
            post(token, "messages/batchDelete", JSONObject().put("ids", ids).toString())
            total += arr.length()
        }
        return total
    }
}
