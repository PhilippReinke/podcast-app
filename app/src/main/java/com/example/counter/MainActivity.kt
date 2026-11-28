package com.example.counter

import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.session.SessionCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = PodcastStore(applicationContext)
        // Start disk IO in parallel with Compose without delaying setContent.
        val library = lifecycleScope.async(Dispatchers.IO) { store.load() }
        enableEdgeToEdge()
        setContent {
            PodcastTheme {
                PodcastApp(store, library)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PodcastApp(store: PodcastStore, library: Deferred<List<Podcast>>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preferences = remember { UiPreferences(context.applicationContext) }
    val initialLibrary = remember(store) { store.peek() }
    var podcasts by remember { mutableStateOf(initialLibrary.orEmpty()) }
    var libraryReady by remember { mutableStateOf(initialLibrary != null) }
    var results by remember { mutableStateOf<List<Podcast>>(emptyList()) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var tab by rememberSaveable { mutableIntStateOf(1) }
    var selectedFeed by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var feedUrl by rememberSaveable { mutableStateOf("") }
    var showFeed by rememberSaveable { mutableStateOf(false) }
    var searched by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(!libraryReady) }
    var showLoading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var connectPlayer by remember { mutableStateOf(false) }
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var hidePlayerBar by rememberSaveable {
        mutableStateOf(preferences.playerHidden)
    }
    var currentTitle by remember { mutableStateOf("") }
    var headerMenu by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val keyboard = LocalSoftwareKeyboardController.current

    fun setPlayerHidden(hidden: Boolean) {
        hidePlayerBar = hidden
        preferences.playerHidden = hidden
        if (hidden) showPlayer = false
    }

    fun work(indicate: Boolean = true, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        showLoading = indicate
        keyboard?.hide()
        scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message = when (error) {
                    is java.net.UnknownHostException ->
                        "Server nicht erreichbar. Bitte Verbindung prüfen."
                    is java.net.SocketTimeoutException ->
                        "Der Server antwortet nicht. Bitte erneut versuchen."
                    is IllegalArgumentException, is IllegalStateException ->
                        error.message ?: "Bitte die Feed-Adresse prüfen."
                    else -> "Podcast konnte nicht geladen werden. " +
                        "Bitte Verbindung und Feed-Adresse prüfen."
                }
            } finally {
                busy = false
                showLoading = false
            }
        }
    }

    fun undoable(label: String, undo: () -> Unit) {
        scope.launch {
            val result = snackbar.showSnackbar(label, "Rückgängig",
                duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }

    fun search() = work {
        results = withContext(Dispatchers.IO) { searchPodcasts(query.trim()) }
        searched = true
    }

    fun subscribe(podcast: Podcast) = work {
        val loaded = withContext(Dispatchers.IO) {
            val fresh = readFeed(podcast.feed)
            fresh.copy(artwork = fresh.artwork.ifBlank { podcast.artwork })
        }
        val updated = podcasts.filterNot { it.feed == loaded.feed } + loaded
        withContext(Dispatchers.IO) { store.save(updated) }
        podcasts = updated
        message = "${loaded.title} abonniert."
    }

    fun refresh(automatic: Boolean = false) = work(indicate = !automatic) {
        var failed = 0
        val updated = withContext(Dispatchers.IO) {
            store.markRefreshAttempt()
            podcasts.map { podcast ->
                try {
                    val fresh = readFeed(podcast.feed)
                    fresh.copy(
                        artwork = fresh.artwork.ifBlank { podcast.artwork },
                        episodes = (fresh.episodes + podcast.episodes)
                        .distinctBy { it.audio }
                        .sortedByDescending { it.published })
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    failed++
                    podcast
                }
            }.also { store.save(it) }
        }
        podcasts = updated
        if (!automatic) {
            message = if (failed == 0) "Alle Podcasts sind aktuell."
                else "$failed Feed(s) nicht erreichbar. Gespeicherte Folgen bleiben."
        }
    }

    LaunchedEffect(Unit) {
        podcasts = library.await()
        libraryReady = true
        busy = false
        if (podcasts.isNotEmpty() && store.shouldRefresh()) {
            refresh(automatic = true)
        }
    }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            message = null
        }
    }
    LaunchedEffect(Unit) {
        // Let the app draw before initializing the background audio service.
        withFrameNanos { }
        withFrameNanos { }
        connectPlayer = true
    }
    DisposableEffect(context, connectPlayer) {
        if (!connectPlayer) return@DisposableEffect onDispose { }
        val executor = Executor { Handler(Looper.getMainLooper()).post(it) }
        val future = MediaController.Builder(
            context, SessionToken(context,
                ComponentName(context, PlaybackService::class.java)),
        ).buildAsync()
        var disposed = false
        future.addListener({
            if (!disposed) {
                try {
                    controller = future.get()
                } catch (_: Exception) {
                    message = "Die Wiedergabe konnte nicht gestartet werden."
                }
            }
        }, executor)
        onDispose {
            disposed = true
            MediaController.releaseFuture(future)
        }
    }

    DisposableEffect(controller) {
        val player = controller
        fun update() {
            currentTitle = player?.mediaMetadata?.title?.toString().orEmpty()
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = update()
            override fun onPlayerError(error: PlaybackException) {
                message = "Wiedergabe fehlgeschlagen. Verbindung oder Download prüfen."
            }
        }
        player?.addListener(listener)
        update()
        onDispose { player?.removeListener(listener) }
    }

    fun play(podcast: Podcast, episode: Episode) {
        val player = controller ?: return
        try {
            setPlayerHidden(false)
            if (player.currentMediaItem?.mediaId == episode.audio) {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
                return
            }
            player.setMediaItem(MediaItem.Builder()
                .setMediaId(episode.audio).setUri(store.playbackUri(episode))
                .setMediaMetadata(MediaMetadata.Builder()
                    .setTitle(episode.title).setArtist(podcast.title)
                    .setArtworkUri(episode.artwork.ifBlank { podcast.artwork }
                        .takeIf { it.isNotBlank() }
                        ?.let(android.net.Uri::parse)).build())
                .build())
            player.prepare()
            player.play()
        } catch (_: Exception) {
            message = "Die Folge konnte nicht geöffnet werden."
        }
    }

    val selected = podcasts.firstOrNull { it.feed == selectedFeed }
    BackHandler(selected != null) { selectedFeed = null }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column {
                if (!hidePlayerBar && currentTitle.isNotBlank()) {
                    controller?.let { player ->
                        PlayerBar(player,
                            expanded = showPlayer,
                            onExpand = { showPlayer = !showPlayer },
                            onHide = { setPlayerHidden(true) },
                            error = { message = it })
                    }
                }
                NavigationBar {
                    listOf(1 to "Bibliothek", 0 to "Entdecken").forEach { (i, title) ->
                        NavigationBarItem(
                            selected = page == i,
                            onClick = { page = i; selectedFeed = null },
                            icon = { AppIcon(if (i == 0) R.drawable.ic_search
                                else R.drawable.ic_library, null) },
                            label = { Text(title) },
                        )
                    }

                }
            }
        },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp,
                vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (page == 0) "Entdecken" else selected?.title ?: "Bibliothek",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (currentTitle.isNotBlank()) {
                    FilledTonalIconButton(onClick = {
                        setPlayerHidden(false)
                        showPlayer = !showPlayer
                    }) {
                        AppIcon(R.drawable.ic_headphones,
                            "Aktuelle Wiedergabe öffnen")
                    }
                }
                if (page == 1) Box {
                    IconButton(onClick = { headerMenu = true }) {
                        AppIcon(R.drawable.ic_more, "Bibliotheksoptionen")
                    }
                    DropdownMenu(expanded = headerMenu,
                        onDismissRequest = { headerMenu = false }) {
                        DropdownMenuItem(text = { Text("Aktualisieren") },
                            enabled = !busy && podcasts.isNotEmpty(),
                            leadingIcon = { AppIcon(R.drawable.ic_refresh, null) },
                            onClick = { headerMenu = false; refresh() })
                    }
                }
            }
            if (showLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (page == 0) {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it },
                            label = { Text("Titel, Thema oder Name") },
                            leadingIcon = { AppIcon(R.drawable.ic_search, null) },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(), singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (query.isNotBlank() && !busy) search()
                            }),
                        )
                    }
                    item {
                        Button(onClick = { search() },
                            enabled = !busy && query.isNotBlank()) {
                            Text("Suchen")
                        }
                    }
                    item {
                        TextButton(onClick = { showFeed = !showFeed }) {
                            Text(if (showFeed) "RSS-Feed ausblenden"
                                else "RSS-Feed manuell hinzufügen")
                        }
                    }
                    if (showFeed) item {
                        OutlinedTextField(
                            value = feedUrl, onValueChange = { feedUrl = it },
                            label = { Text("Feed-URL (https://…)") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri),
                        )
                    }
                    if (showFeed) item {
                        OutlinedButton(
                            onClick = { subscribe(Podcast(feedUrl.trim(), "")) },
                            enabled = !busy && feedUrl.isNotBlank(),
                        ) { Text("Feed abonnieren") }
                    }
                    item { HorizontalDivider() }
                    if (searched && results.isEmpty() && !busy) item {
                        Text("Keine Podcasts gefunden. Probiere einen anderen Namen.")
                    }
                    if (!searched) item {
                        Text("Suche nach Titel oder Thema. Die Suche nutzt das " +
                            "Apple-Podcasts-Verzeichnis für Deutschland.",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    items(results, key = { it.feed }) { podcast ->
                        val subscribed = podcasts.any { it.feed == podcast.feed }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Artwork(podcast, Modifier.size(56.dp))
                            Column(Modifier.weight(1f)) {
                                Text(podcast.title, fontWeight = FontWeight.Bold)
                                Text(podcast.author,
                                    style = MaterialTheme.typography.bodySmall)
                                TextButton(
                                    enabled = !busy && !subscribed,
                                    onClick = { subscribe(podcast) },
                                ) {
                                    Text(if (subscribed) "Abonniert"
                                        else "Abonnieren")
                                }
                            }
                        }
                    }
                }
            } else if (selected != null) {
                Row(Modifier.padding(horizontal = 16.dp)) {
                    TextButton(onClick = { selectedFeed = null }) {
                        Text("Zurück")
                    }
                    TextButton(enabled = !busy, onClick = {
                        work {
                            val updated = podcasts.filterNot {
                                it.feed == selected.feed
                            }
                            withContext(Dispatchers.IO) { store.save(updated) }
                            podcasts = updated
                            selectedFeed = null
                        }
                    }) { Text("Abo beenden") }
                }
                EpisodeList(
                    selected.episodes.map { selected to it }, store,
                    controller, { p, e -> play(p, e) },
                    { message = it }, ::undoable,
                    refreshing = showLoading, onRefresh = { refresh() },
                )
            } else {
                TabRow(selectedTabIndex = tab) {
                    listOf("Abos", "Neue Folgen").forEachIndexed { i, title ->
                        Tab(selected = tab == i, onClick = { tab = i },
                            text = { Text(title) })
                    }
                }
                if (!libraryReady) {
                    // Keep the app frame visible without a false empty-library message.
                    Spacer(Modifier.fillMaxWidth().weight(1f))
                } else if (podcasts.isEmpty()) {
                    EmptyMessage("Noch keine Abos. Füge unter Entdecken " +
                        "deinen ersten Podcast hinzu.")
                } else if (tab == 0) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(96.dp),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        gridItems(podcasts, key = { it.feed }) { podcast ->
                            Column(Modifier.clip(RoundedCornerShape(12.dp))
                                .clickable { selectedFeed = podcast.feed }) {
                                Column(Modifier.padding(4.dp)) {
                                    Artwork(podcast,
                                        Modifier.fillMaxWidth().aspectRatio(1f))
                                    Text(podcast.title, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(top = 8.dp))
                                }
                            }
                        }
                    }
                } else {
                    val episodes = remember(podcasts) {
                        podcasts.flatMap { podcast ->
                            podcast.episodes.map { podcast to it }
                        }.sortedByDescending { it.second.published }
                    }
                    EpisodeList(episodes, store, controller,
                        { p, e -> play(p, e) }, { message = it }, ::undoable,
                        refreshing = showLoading, onRefresh = { refresh() },
                        groupByDay = true)
                }
            }
        }
    }
}

@Composable
private fun EmptyMessage(text: String) {
    Text(text, modifier = Modifier.padding(24.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Artwork(podcast: Podcast, modifier: Modifier,
    address: String = podcast.artwork) {
    val context = LocalContext.current.applicationContext
    val bitmap by produceState(ArtworkCache.peek(address), address) {
        // Reset when a feed changes its artwork; never show the previous cover.
        value = ArtworkCache.peek(address)
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                ArtworkCache.load(context, address)
                    ?: if (address != podcast.artwork) {
                        ArtworkCache.load(context, podcast.artwork)
                    } else null
            }
        }
    }
    Box(modifier.clip(RoundedCornerShape(10.dp))
        .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(image.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(podcast.title.take(1).uppercase(),
                style = MaterialTheme.typography.headlineMedium)
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun PlayerBar(
    player: MediaController,
    expanded: Boolean,
    onExpand: () -> Unit,
    onHide: () -> Unit,
    error: (String) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var mediaId by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var cover by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var downwardDrag by remember { mutableFloatStateOf(0f) }
    val hideThreshold = with(LocalDensity.current) { 48.dp.toPx() }
    val hidePlayer by rememberUpdatedState(onHide)
    var playing by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(0) }
    var sleepRemaining by remember { mutableLongStateOf(0) }
    var showSleep by rememberSaveable { mutableStateOf(false) }
    var minutes by rememberSaveable { mutableStateOf("30") }
    val onError by rememberUpdatedState(error)
    DisposableEffect(player) {
        fun update() {
            mediaId = player.currentMediaItem?.mediaId.orEmpty()
            title = player.mediaMetadata.title?.toString().orEmpty()
            artist = player.mediaMetadata.artist?.toString().orEmpty()
            cover = player.mediaMetadata.artworkUri?.toString().orEmpty()
            playing = player.isPlaying
            buffering = player.playbackState == Player.STATE_BUFFERING
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = update()
            override fun onPlayerError(error: PlaybackException) {
                onError("Wiedergabe fehlgeschlagen. Verbindung oder Download prüfen.")
            }
        }
        player.addListener(listener)
        update()
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition.coerceAtLeast(0)
            duration = player.duration.coerceAtLeast(0)
            val deadline = player.sessionExtras.getLong(PlaybackService.SLEEP_DEADLINE)
            sleepRemaining = (deadline - SystemClock.elapsedRealtime())
                .coerceAtLeast(0)
            delay(500)
        }
    }
    if (title.isEmpty()) return
    if (showSleep) {
        fun setTimer(value: Int) {
            val future = player.sendCustomCommand(
                SessionCommand(PlaybackService.SET_SLEEP_TIMER, Bundle.EMPTY),
                Bundle().apply { putInt(PlaybackService.SLEEP_MINUTES, value) },
            )
            future.addListener({
                runCatching { future.get() }.onFailure {
                    onError("Der Einschlaftimer konnte nicht eingestellt werden.")
                }.onSuccess {
                    if (it.resultCode != androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                        onError("Der Einschlaftimer konnte nicht eingestellt werden.")
                    }
                }
            }, Executor { it.run() })
            showSleep = false
        }
        AlertDialog(
            onDismissRequest = { showSleep = false },
            title = { Text("Einschlaftimer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Wiedergabe nach Ablauf pausieren. " +
                        "Der Timer läuft auch im Hintergrund weiter.")
                    if (sleepRemaining > 0) Text("Noch ${time(sleepRemaining)}")
                    OutlinedTextField(
                        value = minutes,
                        onValueChange = { input ->
                            if (input.length <= 4 && input.all { it.isDigit() }) {
                                minutes = input
                            }
                        },
                        label = { Text("Minuten (1–1440)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number),
                    )
                    Row {
                        listOf(15, 30, 60).forEach { value ->
                            TextButton(onClick = { minutes = value.toString() }) {
                                Text("$value Min.")
                            }
                        }
                    }
                    if (sleepRemaining > 0) TextButton(onClick = { setTimer(0) }) {
                        Text("Timer ausschalten")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = minutes.toIntOrNull() in 1..1440,
                    onClick = { setTimer(minutes.toInt()) },
                ) { Text("Starten") }
            },
            dismissButton = {
                TextButton(onClick = { showSleep = false }) { Text("Abbrechen") }
            },
        )
    }
    fun togglePlayback() {
        if (player.playWhenReady) player.pause() else {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp,
            vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column {
            Row(Modifier.fillMaxWidth().pointerInput(hideThreshold) {
                detectVerticalDragGestures(
                    onDragStart = { downwardDrag = 0f },
                    onDragCancel = { downwardDrag = 0f },
                    onDragEnd = {
                        if (downwardDrag > hideThreshold) hidePlayer()
                        downwardDrag = 0f
                    },
                ) { change, amount ->
                    change.consume()
                    downwardDrag = (downwardDrag + amount).coerceAtLeast(0f)
                }
            }.padding(start = 10.dp, end = 4.dp,
                top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(onClick = onExpand),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Artwork(Podcast("", title, artwork = cover),
                        Modifier.size(44.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        Text(if (sleepRemaining > 0)
                            "$artist · Timer ${time(sleepRemaining)}" else artist,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                FilledIconButton(onClick = { togglePlayback() }) {
                    AppIcon(if (playing || buffering) R.drawable.ic_pause
                        else R.drawable.ic_play,
                        if (playing || buffering) "Pause" else "Weiter")
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        AppIcon(R.drawable.ic_more, "Wiedergabeoptionen")
                    }
                    DropdownMenu(expanded = menu,
                        onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Einschlaftimer") },
                            onClick = { menu = false; showSleep = true })
                        DropdownMenuItem(text = { Text("Player ausblenden") },
                            onClick = { menu = false; onHide() })
                        DropdownMenuItem(text = { Text("Wiedergabe beenden") },
                            onClick = {
                                menu = false
                                onHide()
                                val future = player.sendCustomCommand(
                                    SessionCommand(PlaybackService.STOP_PLAYBACK,
                                        Bundle.EMPTY), Bundle.EMPTY)
                                future.addListener({
                                    if (runCatching { future.get().resultCode }
                                            .getOrNull() !=
                                        androidx.media3.session.SessionResult.RESULT_SUCCESS) {
                                        onError("Wiedergabe konnte nicht beendet werden.")
                                    }
                                }, Executor { it.run() })
                            })
                    }
                }
            }
            if (buffering) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (!expanded && duration > 0) {
                LinearProgressIndicator(
                    progress = { (position.toFloat() / duration).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp))
            }
            if (expanded) {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    var seekPosition by remember(player, mediaId) {
                        mutableStateOf<Float?>(null)
                    }
                    val interactions = remember(player, mediaId) { MutableInteractionSource() }
                    val seekScope = rememberCoroutineScope()
                    LaunchedEffect(interactions) {
                        interactions.interactions.collect {
                            if (it is DragInteraction.Cancel) seekPosition = null
                        }
                    }
                    val preview = seekPosition
                    val popupOffset = with(LocalDensity.current) { (-40).dp.roundToPx() }
                    if (duration > 0) Slider(
                        value = (preview ?: position.toFloat())
                            .coerceIn(0f, duration.toFloat()),
                        onValueChange = { seekPosition = it },
                        onValueChangeFinished = {
                            seekScope.launch {
                                // Slider also finishes cancelled drags. Allow its
                                // Cancel interaction to clear the preview first.
                                withFrameNanos { }
                                seekPosition?.let { target ->
                                    if (player.currentMediaItem?.mediaId == mediaId) {
                                        val end = player.duration.takeIf { it > 0 } ?: duration
                                        position = target.toLong().coerceIn(0, end)
                                        player.seekTo(position)
                                    }
                                }
                                seekPosition = null
                            }
                        },
                        interactionSource = interactions,
                        thumb = {
                            Box {
                                SliderDefaults.Thumb(interactionSource = interactions)
                                if (preview != null) Popup(
                                    alignment = Alignment.TopCenter,
                                    offset = IntOffset(0, popupOffset)) {
                                    Surface(shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.inverseSurface,
                                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                                        shadowElevation = 4.dp) {
                                        Text("Ziel: ${time(preview.toLong())}",
                                            style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.padding(horizontal = 12.dp,
                                                vertical = 8.dp))
                                    }
                                }
                            }
                        },
                        valueRange = 0f..duration.toFloat())
                    Row(Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(time(position), style = MaterialTheme.typography.labelSmall)
                        Text(time(duration), style = MaterialTheme.typography.labelSmall)
                    }
                    Row(Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            player.seekTo((player.currentPosition - 15_000).coerceAtLeast(0))
                        }) { Text("−15 s") }
                        TextButton(onClick = { showSleep = true }) {
                            Text(if (sleepRemaining > 0) time(sleepRemaining)
                                else "Schlaftimer")
                        }
                        TextButton(onClick = {
                            val end = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                            player.seekTo((player.currentPosition + 30_000).coerceAtMost(end))
                        }) { Text("+30 s") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppIcon(resource: Int, description: String?) {
    Icon(painterResource(resource), contentDescription = description)
}

internal fun time(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return "%d:%02d".format(Locale.GERMANY, seconds / 60, seconds % 60)
}
