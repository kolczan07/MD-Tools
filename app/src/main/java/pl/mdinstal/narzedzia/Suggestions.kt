package pl.mdinstal.narzedzia

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

// ─────────────────────────────────────────────────────────────────────
//  PODOBNE UTWORY (miksy YouTube Music, bez logowania)
// ─────────────────────────────────────────────────────────────────────

object Suggest {
    private val cache = ConcurrentHashMap<String, Pair<List<Track>, Long>>()

    /** Utwory podobne do [id]. Najpierw miks muzyczny, w razie niepowodzenia zwykły miks YouTube. */
    fun related(id: String): List<Track> {
        cache[id]?.let { if (SystemClock.elapsedRealtime() - it.second < 30 * 60_000L) return it.first }
        var error: Exception? = null
        for (prefix in listOf("RDAMVM", "RD")) {
            try {
                // filtr długości odsiewa shorty, transmisje i wielogodzinne składanki
                val l = YtNp.mixTracks("https://www.youtube.com/watch?v=$id&list=$prefix$id")
                    .filter { it.id != id && it.durationSec in 45L..720L }
                if (l.isNotEmpty()) {
                    cache[id] = l to SystemClock.elapsedRealtime()
                    return l
                }
            } catch (e: Exception) {
                error = e
            }
        }
        error?.let { throw it }
        return emptyList()
    }
}

// ─────────────────────────────────────────────────────────────────────
//  AUTOODTWARZANIE (działa w usłudze odtwarzacza)
// ─────────────────────────────────────────────────────────────────────

/** Gdy w kolejce YT Music gra ostatni utwór, dokłada podobne. */
class AutoPlay(private val ctx: Context, private val player: ExoPlayer, private val scope: CoroutineScope) {
    private var loading = false
    private var seedId: String? = null
    private var attempts = 0
    private var retryAt = 0L
    private var skipped = 0

    fun reset() { seedId = null }

    fun playbackOk() { skipped = 0 }

    /** Propozycja, której nie da się odtworzyć, nie może zatrzymać muzyki (max 3 pod rząd). */
    fun skipBroken() {
        val cur = player.currentMediaItem ?: return
        if (!cur.isAuto || !player.hasNextMediaItem() || skipped >= 3) return
        skipped++
        player.seekToNextMediaItem()
        player.prepare()
    }

    private fun wantsMore(): Boolean {
        val cur = player.currentMediaItem ?: return false
        return Prefs.autoplay(ctx) &&
            cur.localConfiguration?.uri?.scheme == "ytm" &&
            player.playbackState != Player.STATE_IDLE &&
            player.repeatMode == Player.REPEAT_MODE_OFF &&
            !player.hasNextMediaItem()
    }

    fun tick() {
        if (loading || !wantsMore()) return
        val seed = player.currentMediaItem?.mediaId ?: return
        if (seed != seedId) {
            seedId = seed
            attempts = 0
            retryAt = 0L
        }
        if (attempts >= 4 || SystemClock.elapsedRealtime() < retryAt) return
        attempts++
        loading = true
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) {
                    try { Suggest.related(seed) } catch (e: Exception) { emptyList() }
                }
                // w międzyczasie użytkownik mógł zmienić kolejkę albo wyłączyć autoodtwarzanie
                if (!wantsMore() || player.currentMediaItem?.mediaId != seed) return@launch
                val queued = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
                val recent = MusicStore.history(ctx).take(40).map { it.id }.toSet()
                val fresh = found.filter { it.id !in queued }
                val add = fresh.filter { it.id !in recent }.ifEmpty { fresh }.take(10)
                if (add.isNotEmpty()) append(add)
            } finally {
                loading = false
                retryAt = SystemClock.elapsedRealtime() + 5000L * attempts * attempts
            }
        }
    }

    private fun append(tracks: List<Track>) {
        val first = player.mediaItemCount
        val ended = player.playbackState == Player.STATE_ENDED
        // przy losowej kolejności propozycje muszą trafić na koniec, a nie przed bieżący utwór
        val order = if (player.shuffleModeEnabled) playOrder() else null
        player.addMediaItems(tracks.map { it.toMediaItem(auto = true) })
        if (order != null) {
            val all = (order + (first until first + tracks.size)).toIntArray()
            player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(all, System.nanoTime()))
        }
        // propozycje dotarły już po wybrzmieniu ostatniego utworu
        if (ended) player.seekTo(first, 0L)
    }

    private fun playOrder(): List<Int> {
        val timeline = player.currentTimeline
        val out = ArrayList<Int>()
        var i = timeline.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET) {
            out.add(i)
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
        }
        return out
    }
}

// ─────────────────────────────────────────────────────────────────────
//  ZAKŁADKA „DLA CIEBIE”
// ─────────────────────────────────────────────────────────────────────

/** Propozycje pamiętane przez pół godziny, żeby przełączanie zakładek nie pobierało ich od nowa. */
private object ForYouCache {
    var tracks: List<Track> = emptyList()
    var time = 0L
}

/** Do czterech wykonawców, których słuchasz najczęściej; każdy z ostatnio wybranym utworem. */
private fun mixSeeds(picks: List<Track>, history: List<Track>): List<Track> {
    val all = (picks + history).distinctBy { it.id }
    val count = all.groupingBy { it.artist.lowercase() }.eachCount()
    return all.filter { it.artist.isNotBlank() }
        .distinctBy { it.artist.lowercase() }
        .sortedByDescending { count[it.artist.lowercase()] ?: 0 }
        .take(4)
}

/** Podobne do kilku utworów naraz, przeplatane, bez tych już znanych. */
private suspend fun recommend(seeds: List<Track>, known: Set<String>): List<Track> = coroutineScope {
    val parts = seeds.map { s ->
        async(Dispatchers.IO) {
            try { Suggest.related(s.id) } catch (e: Exception) { emptyList() }
        }
    }.awaitAll()
    val longest = parts.maxOfOrNull { it.size } ?: 0
    (0 until longest).flatMap { i -> parts.mapNotNull { it.getOrNull(i) } }
        .distinctBy { it.id }
        .filter { it.id !in known }
        .take(20)
}

@Composable
fun ColumnScope.ForYouTab(
    history: List<Track>,
    lists: List<Playlist>,
    nowId: String?,
    autoplay: Boolean,
    onAutoplay: (Boolean) -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onPlayMix: (List<Track>) -> Unit,
    onAdd: (Track) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val red = Color(0xFFFF0000)
    // lista miksów nie przeskakuje pod palcem w trakcie grania: liczymy ją przy wejściu na zakładkę
    val seeds = remember(history.isEmpty()) { mixSeeds(MusicStore.picks(ctx), history) }
    var tracks by remember { mutableStateOf(ForYouCache.tracks) }
    var loading by remember { mutableStateOf(false) }
    var mixLoading by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }

    LaunchedEffect(refresh, seeds) {
        if (seeds.isEmpty()) {
            tracks = emptyList()
            ForYouCache.tracks = emptyList()
            return@LaunchedEffect
        }
        val fresh = ForYouCache.tracks.isNotEmpty() && SystemClock.elapsedRealtime() - ForYouCache.time < 30 * 60_000L
        if (refresh == 0 && fresh) {
            tracks = ForYouCache.tracks
            return@LaunchedEffect
        }
        loading = true
        message = ""
        val picks = MusicStore.picks(ctx).ifEmpty { history }
        // po „Odśwież” bierzemy losowe z ostatnio słuchanych, żeby pojawiło się coś innego
        val from = if (refresh == 0) seeds.take(3) else picks.take(30).shuffled().take(3)
        val known = (history + picks + lists.flatMap { it.tracks }).map { it.id }.toSet()
        val r = recommend(from, known)
        if (r.isEmpty()) {
            message = "Nie udało się pobrać propozycji. Sprawdź internet i spróbuj odświeżyć."
        } else {
            tracks = r
            ForYouCache.tracks = r
            ForYouCache.time = SystemClock.elapsedRealtime()
        }
        loading = false
    }

    fun playMix(seed: Track) {
        if (mixLoading.isNotEmpty()) return
        mixLoading = seed.id
        message = ""
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { Suggest.related(seed.id) }
                onPlayMix(listOf(seed) + r)
            } catch (e: Exception) {
                message = "Nie udało się wczytać miksu: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                mixLoading = ""
            }
        }
    }

    val cardShape = RoundedCornerShape(16.dp)

    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
        if (seeds.isEmpty()) {
            item { SubText("Zagraj kilka utworów z zakładki Szukaj albo ze swoich playlist, a pojawią się tu miksy i propozycje.") }
        } else {
            item { ForYouTitle("Miksy dla Ciebie") }
            items(seeds.chunked(2)) { pair ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { s ->
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(cardShape)
                                .background(cs.surface)
                                .border(1.dp, cs.outlineVariant, cardShape)
                                .clickable { playMix(s) }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Thumb(s.thumb, 44.dp)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Mix: " + s.artist, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = cs.onSurface)
                                if (mixLoading == s.id) Text("Wczytuję…", fontSize = 11.sp, color = red)
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { ForYouTitle("Może Ci się spodobać") }
                    IconButton(onClick = { if (!loading) refresh++ }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Odśwież propozycje", tint = cs.onSurfaceVariant)
                    }
                }
            }
            if (loading) item { SubText("Szukam propozycji…", Modifier.padding(bottom = 6.dp)) }
            if (message.isNotEmpty()) item { SubText(message, Modifier.padding(bottom = 6.dp)) }
            items(tracks.size) { i ->
                val t = tracks[i]
                Column(Modifier.fillMaxWidth().background(cs.surface)) {
                    TrackRow(
                        t,
                        current = nowId == t.id,
                        onPlay = { onPlay(tracks, i) },
                        actionIcon = Icons.Filled.Add,
                        actionDesc = "Dodaj do playlisty",
                        onAction = { onAdd(t) }
                    )
                }
            }
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = if (nowId == null) 10.dp else 0.dp)
            .clip(cardShape)
            .background(cs.surface)
            .border(1.dp, cs.outlineVariant, cardShape)
            .clickable { onAutoplay(!autoplay) }
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Autoodtwarzanie", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = cs.onSurface)
            Text("Po końcu kolejki graj podobne", fontSize = 12.sp, color = cs.onSurfaceVariant)
        }
        Switch(
            checked = autoplay,
            onCheckedChange = onAutoplay,
            colors = SwitchDefaults.colors(checkedTrackColor = red, checkedThumbColor = Color.White)
        )
    }
}

@Composable
private fun ForYouTitle(text: String) {
    Text(
        text,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
    )
}
