package pl.mdinstal.narzedzia

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Synchronizacja przy otwarciu aplikacji: Iglu (logowanie, token i lista pomp), Asaj (dokumenty i limit)
 * oraz poczta. Wszystko leci równolegle w tle, bez odcisku palca; podgląd Iglu i Asaj nadal jest nim chroniony.
 * Iglu i Asaj potrzebują WebView, więc tu są tylko flagi, a ukryte widoki rysuje [App].
 */
object AutoSync {
    private const val TAG = "AutoSync"

    /** Po udanej synchronizacji kolejna (przy powrocie do aplikacji) dopiero po tym czasie. */
    private const val FRESH_MS = 5 * 60_000L

    var igluRunning by mutableStateOf(false)
        private set
    var asajRunning by mutableStateOf(false)
        private set

    /** Ekran Asaj sam pobiera dane, więc nie uruchamiamy wtedy drugiej sesji w tle. */
    @Volatile var asajScreenOpen = false

    private var mailRunning = false
    private var igluOkAt = 0L
    private var asajOkAt = 0L
    private var mailOkAt = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun stale(at: Long) = System.currentTimeMillis() - at > FRESH_MS

    /** Wołane przy każdym wejściu do aplikacji (MainActivity.onStart). */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        // Iglu także wtedy, gdy token w pamięci stracił ważność.
        if (!IgluToken.valid() || stale(igluOkAt)) requestIglu()
        if (!asajRunning && !asajScreenOpen && stale(asajOkAt)) {
            scope.launch {
                val go = withContext(Dispatchers.IO) { Prefs.asajCreds(app) != null && !Prefs.asajLoginBlocked(app) }
                if (go && !asajScreenOpen) asajRunning = true
            }
        }
        if (!mailRunning && stale(mailOkAt)) {
            mailRunning = true
            scope.launch {
                try {
                    if (syncMail(app)) mailOkAt = System.currentTimeMillis()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.d(TAG, "poczta: ${e.message}")
                } finally {
                    mailRunning = false
                }
            }
        }
    }

    fun requestIglu() {
        igluRunning = true
    }

    fun igluDone(ok: Boolean) {
        if (ok) igluOkAt = System.currentTimeMillis()
        igluRunning = false
    }

    fun asajDone(ok: Boolean) {
        if (ok) asajOkAt = System.currentTimeMillis()
        asajRunning = false
    }

    /** Pobiera listę Odebranych (zostaje w pamięci podręcznej), licznik nieprzeczytanych i treść najnowszych wątków IMAP. */
    private suspend fun syncMail(app: Context): Boolean = withContext(Dispatchers.IO) {
        if (!Prefs.mailConfigured(app) || Prefs.mailLoginBlocked(app)) return@withContext false
        val token = if (MailApi.isImap(app)) {
            "imap"
        } else {
            // Bez zgody Google w tle nic nie zrobimy: o zgodę poprosi ekran Poczty.
            (GmailApi.authorize(app, Prefs.mailAccount(app)) as? DriveAuth.Token)?.token ?: return@withContext false
        }
        val rows = MailApi.list(app, token, "INBOX", null, "", false).first
        Prefs.setMailUnread(app, MailApi.inboxUnread(app, token))
        MailApi.prefetch(app, rows.take(15).map { it.id })
        true
    }
}
