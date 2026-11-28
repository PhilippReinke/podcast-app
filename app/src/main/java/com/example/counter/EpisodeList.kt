package com.example.counter

import android.content.SharedPreferences
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class EpisodeStatus(
    val position: Long, val duration: Long, val heard: Boolean, val saved: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeList(
    episodes: List<Pair<Podcast, Episode>>,
    store: PodcastStore,
    player: MediaController?,
    play: (Podcast, Episode) -> Unit,
    error: (String) -> Unit,
    undoable: (String, () -> Unit) -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    groupByDay: Boolean = false,
) {
    val context = LocalContext.current
    val history = remember { PlaybackHistory(context.applicationContext) }
    val preferences = remember { UiPreferences(context.applicationContext) }
    var revision by remember { mutableIntStateOf(0) }
    var currentId by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }
    var downloads by remember { mutableStateOf<Map<String, DownloadState>>(emptyMap()) }
    var filter by rememberSaveable(groupByDay) {
        mutableIntStateOf(if (groupByDay) preferences.inboxFilter else 0)
    }
    val scope = rememberCoroutineScope()
    DisposableEffect(history) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            revision++
        }
        history.listen(listener)
        onDispose { history.unlisten(listener) }
    }
    DisposableEffect(player) {
        fun update() {
            currentId = player?.currentMediaItem?.mediaId.orEmpty()
            playing = player?.playWhenReady == true &&
                player.playbackState != Player.STATE_ENDED
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = update()
        }
        player?.addListener(listener)
        update()
        onDispose { player?.removeListener(listener) }
    }
    suspend fun updateDownloads() {
        downloads = withContext(Dispatchers.IO) {
            store.downloadStates(episodes.map { it.second })
        }
    }
    LaunchedEffect(episodes) {
        while (true) {
            updateDownloads()
            delay(2000)
        }
    }
    val filtered = remember(episodes, filter, revision, downloads) {
        episodes.filter { (_, episode) ->
            when (filter) {
                1 -> !history.heard(episode.audio)
                2 -> downloads[episode.audio] == DownloadState.COMPLETE
                3 -> history.bookmarked(episode.audio)
                else -> true
            }
        }
    }
    var visibleCount by rememberSaveable(filter) { mutableIntStateOf(30) }
    val visible = remember(filtered, visibleCount) { filtered.take(visibleCount) }
    val statuses = remember(visible, revision) {
        visible.associate { (_, episode) ->
            val id = episode.audio
            id to EpisodeStatus(history.position(id), history.duration(id),
                history.heard(id), history.bookmarked(id))
        }
    }
    val largeText = LocalDensity.current.fontScale > 1.15f
    Column(Modifier.fillMaxWidth()) {
        val filterModifier = if (largeText) Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState()) else Modifier.fillMaxWidth()
        Row(filterModifier.padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Alle", "Ungehört", "Downloads", "Für später")
                .forEachIndexed { index, title ->
                    val active = filter == index
                    Surface(onClick = {
                        filter = index
                        if (groupByDay) preferences.inboxFilter = index
                    },
                        modifier = (if (largeText) Modifier.widthIn(min = 64.dp)
                            else Modifier.weight(listOf(0.7f, 1.1f, 1.25f, 1.15f)[index]))
                            .heightIn(min = 48.dp).semantics {
                                selected = active
                                role = Role.Tab
                            },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                        color = if (active) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant) {
                        Box(Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center) {
                            Text(title, style = MaterialTheme.typography.labelMedium,
                                maxLines = 1)
                        }
                    }
                }
        }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh,
            modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 12.dp)) {
                if (visible.isEmpty()) item {
                    Column(Modifier.fillParentMaxWidth().padding(24.dp)) {
                        Text(when (filter) {
                            1 -> "Alles gehört."
                            2 -> "Noch keine Downloads."
                            3 -> "Noch nichts vorgemerkt."
                            else -> "Noch keine Folgen."
                        }, style = MaterialTheme.typography.titleMedium)
                        Text(when (filter) {
                            2 -> "Lade eine Folge über ihr Menü herunter."
                            3 -> "Merke Folgen über ihr Menü für später."
                            else -> "Ziehe die Liste nach unten, um sie zu aktualisieren."
                        }, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                }
                val groups = if (groupByDay) visible.groupBy {
                    episodeDay(it.second.published)
                } else mapOf("" to visible)
                groups.forEach { (day, entries) ->
                    if (groupByDay) item(key = "day:$day") {
                        Text(day, modifier = Modifier.fillMaxWidth()
                            .padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
                            .semantics { heading() },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(entries, key = { it.first.feed + "\n" + it.second.audio }) {
                            (podcast, episode) ->
                        val status = statuses.getValue(episode.audio)
                        val download = downloads[episode.audio] ?: DownloadState.NONE
                        var menu by remember { mutableStateOf(false) }
                        var showDescription by rememberSaveable { mutableStateOf(false) }
                        var menuDownload by remember { mutableStateOf<DownloadState?>(null) }
                        if (showDescription) {
                            AlertDialog(
                                onDismissRequest = { showDescription = false },
                                title = { Text(episode.title) },
                                text = {
                                    SelectionContainer {
                                        EpisodeDescription(episode, podcast.feed,
                                            modifier = Modifier.heightIn(max = 360.dp)
                                                .verticalScroll(rememberScrollState()),
                                            error = error)
                                    }
                                },
                                confirmButton = {
                                    TextButton(onClick = { showDescription = false }) {
                                        Text("Schließen")
                                    }
                                })
                        }
                        LaunchedEffect(menu, download) {
                            if (menu) menuDownload = withContext(Dispatchers.IO) {
                                store.downloadState(episode)
                            }
                        }
                        fun toggleHeard() {
                            val before = history.heard(episode.audio)
                            history.markHeard(episode.audio, !before)
                            undoable(if (before) "Als ungehört markiert"
                                else "Als gehört markiert") {
                                history.markHeard(episode.audio, before)
                            }
                        }
                        fun toggleSaved() {
                            history.bookmark(episode.audio,
                                !history.bookmarked(episode.audio))
                        }
                        Column(Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)) {
                            Row(Modifier.fillMaxWidth().padding(start = 16.dp,
                                end = 4.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                val active = currentId == episode.audio && playing
                                val playbackLabel = if (active) "Pause: ${episode.title}"
                                    else "Abspielen: ${episode.title}"
                                Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = player != null, role = Role.Button,
                                        onClickLabel = playbackLabel) {
                                        if (active) player?.pause() else play(podcast, episode)
                                    }.semantics { contentDescription = playbackLabel }) {
                                    Artwork(podcast, Modifier.fillMaxSize(),
                                        episode.artwork.ifBlank { podcast.artwork })
                                    Box(Modifier.align(Alignment.BottomEnd).padding(3.dp)
                                        .size(20.dp).background(
                                            Color(0xFF303840).copy(alpha = 0.55f), CircleShape),
                                        contentAlignment = Alignment.Center) {
                                        Icon(painterResource(if (active) R.drawable.ic_pause
                                            else R.drawable.ic_play), contentDescription = null,
                                            modifier = Modifier.size(14.dp), tint = Color.White)
                                    }
                                }
                                Column(Modifier.weight(1f)
                                    .padding(start = 12.dp, end = 4.dp)) {
                                    Text(podcast.title, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(episode.title, maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.padding(vertical = 2.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (download == DownloadState.COMPLETE) {
                                            Icon(painterResource(R.drawable.ic_download),
                                                "Offline verfügbar", Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.primary)
                                        }
                                        if (status.saved) {
                                            Icon(painterResource(R.drawable.ic_bookmark),
                                                "Für später gemerkt", Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.primary)
                                        }
                                        Text(statusLabel(status, episode.published),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (status.position > 0 && status.duration > 0 &&
                                        !status.heard) {
                                        LinearProgressIndicator(
                                            progress = {
                                                (status.position.toFloat() / status.duration)
                                                    .coerceIn(0f, 1f)
                                            },
                                            modifier = Modifier.padding(top = 6.dp)
                                                .fillMaxWidth().height(3.dp),
                                            gapSize = 0.dp,
                                            drawStopIndicator = {})
                                    }
                                    if (download == DownloadState.ACTIVE) {
                                        Text("Download läuft …",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                    if (download == DownloadState.FAILED) {
                                        Text("Download fehlgeschlagen",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                Box {
                                    IconButton(onClick = { menuDownload = null; menu = true }) {
                                        AppIcon(R.drawable.ic_more,
                                            "Folgenoptionen: ${episode.title}")
                                    }
                                    DropdownMenu(expanded = menu,
                                        onDismissRequest = { menu = false }) {
                                        DropdownMenuItem(text = { Text("Beschreibung anzeigen") },
                                            onClick = { menu = false; showDescription = true })
                                        DropdownMenuItem(text = {
                                            Text(if (status.heard) "Als ungehört markieren"
                                                else "Als gehört markieren")
                                        }, onClick = { menu = false; toggleHeard() })
                                        DropdownMenuItem(text = {
                                            Text(if (status.saved) "Nicht mehr vormerken"
                                                else "Für später merken")
                                        }, onClick = { menu = false; toggleSaved() })
                                        DropdownMenuItem(text = {
                                            Text(when (menuDownload) {
                                                null -> "Download prüfen …"
                                                DownloadState.COMPLETE -> "Download löschen"
                                                DownloadState.ACTIVE -> "Download abbrechen"
                                                DownloadState.FAILED -> "Download erneut starten"
                                                else -> "Herunterladen"
                                            })
                                        }, enabled = menuDownload != null, onClick = {
                                            val requested = menuDownload
                                            menu = false
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        val current = store.downloadState(episode)
                                                        if (requested == DownloadState.COMPLETE ||
                                                            requested == DownloadState.ACTIVE) {
                                                            if (current == DownloadState.COMPLETE ||
                                                                current == DownloadState.ACTIVE) {
                                                                store.removeDownload(episode)
                                                            }
                                                        } else if (current != DownloadState.COMPLETE &&
                                                            current != DownloadState.ACTIVE) {
                                                            store.download(episode, podcast)
                                                        }
                                                    }
                                                    updateDownloads()
                                                } catch (e: Exception) {
                                                    if (e is CancellationException) throw e
                                                    error("Download nicht möglich. Bitte erneut versuchen.")
                                                }
                                            }
                                        })
                                    }
                                }
                            }
                            HorizontalDivider(Modifier.padding(start = 92.dp),
                                color = MaterialTheme.colorScheme.outlineVariant
                                    .copy(alpha = 0.5f))
                        }
                    }
                }
                if (visible.size < filtered.size) item(key = "load-more") {
                    LaunchedEffect(visibleCount) {
                        delay(250)
                        visibleCount += 30
                    }
                    Text("Weitere Folgen werden geladen …",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun statusLabel(status: EpisodeStatus, published: Long): String = when {
    status.heard -> "Gehört"
    status.position > 0 && status.duration > 0 ->
        "${time(status.position.coerceAtMost(status.duration))} / ${time(status.duration)}"
    status.position > 0 -> "Begonnen · ${time(status.position)}"
    published > 0 -> SimpleDateFormat("d. MMM", Locale.GERMANY).format(Date(published))
    else -> "Ungehört"
}

private fun episodeDay(published: Long): String {
    if (published <= 0) return "Ohne Datum"
    val today = Calendar.getInstance()
    val date = Calendar.getInstance().apply { timeInMillis = published }
    fun sameDay() = today.get(Calendar.YEAR) == date.get(Calendar.YEAR) &&
        today.get(Calendar.DAY_OF_YEAR) == date.get(Calendar.DAY_OF_YEAR)
    if (sameDay()) return "Heute"
    today.add(Calendar.DAY_OF_YEAR, -1)
    if (sameDay()) return "Gestern"
    return SimpleDateFormat("EEEE, d. MMMM", Locale.GERMANY).format(Date(published))
}
