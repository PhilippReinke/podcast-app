package com.example.counter

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale

internal data class Episode(
    val title: String,
    val audio: String,
    val published: Long = 0,
    val artwork: String = "",
    val description: String = "",
    val descriptionHtml: String = "",
)

internal data class Podcast(
    val feed: String,
    val title: String,
    val author: String = "",
    val artwork: String = "",
    val episodes: List<Episode> = emptyList(),
)

internal fun httpBytes(address: String, limit: Int = 8 * 1024 * 1024): ByteArray {
    val url = URL(address)
    require(url.protocol in listOf("http", "https")) {
        "Bitte eine HTTP- oder HTTPS-Adresse eingeben."
    }
    val connection = url.openConnection() as HttpURLConnection
    connection.connectTimeout = 15_000
    connection.readTimeout = 20_000
    connection.setRequestProperty("User-Agent", "SimplePodcasts/1.0")
    try {
        check(connection.responseCode in 200..299) {
            "Server antwortet mit HTTP ${connection.responseCode}."
        }
        return connection.inputStream.use {
            val bytes = it.readBytesLimited(limit)
            check(bytes.size <= limit) { "Die Datei ist zu groß." }
            bytes
        }
    } finally {
        connection.disconnect()
    }
}

private fun java.io.InputStream.readBytesLimited(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (output.size() <= limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal fun searchPodcasts(query: String): List<Podcast> {
    val term = java.net.URLEncoder.encode(query, "UTF-8")
    val url = "https://itunes.apple.com/search?media=podcast&entity=podcast" +
        "&country=DE&limit=30&term=$term"
    val results = JSONObject(String(httpBytes(url), Charsets.UTF_8))
        .getJSONArray("results")
    return (0 until results.length()).mapNotNull { index ->
        val item = results.getJSONObject(index)
        val feed = item.optString("feedUrl")
        if (feed.isBlank()) null else Podcast(
            feed, item.optString("collectionName"),
            item.optString("artistName"), item.optString("artworkUrl600"),
        )
    }.distinctBy { it.feed }
}

private class FeedElement(
    val name: String,
    val attributes: Map<String, String>,
) {
    val elements = mutableListOf<FeedElement>()
    val content = StringBuilder()
    val markup = StringBuilder()
    val textContent: String get() = content.toString()
    fun getAttribute(name: String) = attributes[name].orEmpty()
    fun children(name: String) = elements.filter { it.name == name }
    fun text(name: String) =
        children(name).firstOrNull()?.textContent?.trim().orEmpty()
}

private fun parseXml(bytes: ByteArray): FeedElement {
    val parser = android.util.Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setInput(bytes.inputStream(), null)
    val stack = mutableListOf<FeedElement>()
    var root: FeedElement? = null
    while (true) {
        when (parser.nextToken()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.DOCDECL -> error("Feeds mit DTD werden nicht unterstützt.")
            XmlPullParser.START_TAG -> {
                require(stack.size < 128) { "Der Feed ist zu tief verschachtelt." }
                val element = FeedElement(parser.name,
                    (0 until parser.attributeCount).associate {
                        parser.getAttributeName(it) to parser.getAttributeValue(it)
                    })
                stack.lastOrNull()?.elements?.add(element)
                if (root == null) root = element
                stack.add(element)
            }
            XmlPullParser.END_TAG -> {
                val element = stack.removeAt(stack.lastIndex)
                val href = element.getAttribute("href").takeIf { element.name == "a" }
                    ?.let { " href=\"${android.text.TextUtils.htmlEncode(it)}\"" }.orEmpty()
                stack.lastOrNull()?.markup?.append(
                    "<${element.name}$href>${element.markup}</${element.name}>")
            }
            XmlPullParser.TEXT, XmlPullParser.CDSECT,
            XmlPullParser.ENTITY_REF -> {
                parser.text?.let {
                    stack.lastOrNull()?.content?.append(it)
                    stack.lastOrNull()?.markup?.append(it)
                }
            }
        }
    }
    return requireNotNull(root) { "Der Feed ist leer." }
}

internal fun readFeed(address: String): Podcast {
    val root = parseXml(httpBytes(address))
    val channel = root.children("channel").firstOrNull() ?: root
    val title = channel.text("title")
    require(title.isNotBlank()) { "Kein gültiger Podcast-Feed gefunden." }
    val artwork = channel.children("image").firstNotNullOfOrNull {
        it.getAttribute("href").ifBlank { it.text("url") }
            .takeIf { url -> url.isNotBlank() }
    }.orEmpty().ifBlank {
        channel.children("logo").firstOrNull()?.textContent.orEmpty()
    }
    val entries = channel.children("item") + channel.children("entry")
    val episodes = entries.mapNotNull { item ->
        val enclosure = item.children("enclosure").firstOrNull()
        val audio = enclosure?.getAttribute("url").orEmpty().ifBlank {
            item.children("link").firstOrNull {
                it.getAttribute("rel") == "enclosure"
            }?.getAttribute("href").orEmpty()
        }
        if (audio.isBlank()) return@mapNotNull null
        val absolute = URL(URL(address), audio).toString()
        if (Uri.parse(absolute).scheme !in listOf("http", "https")) {
            return@mapNotNull null
        }
        val date = item.text("pubDate").ifBlank { item.text("published") }
        val timestamp = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z",
            "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        ).firstNotNullOfOrNull { pattern ->
            runCatching {
                SimpleDateFormat(pattern, Locale.US).parse(date)?.time
            }.getOrNull()
        } ?: 0
        val image = item.children("image").firstNotNullOfOrNull {
            it.getAttribute("href").ifBlank { it.text("url") }
                .takeIf(String::isNotBlank)
        } ?: item.children("thumbnail").firstOrNull()?.getAttribute("url").orEmpty()
        val imageUrl = runCatching {
            if (image.isBlank()) "" else URL(URL(address), image).toString()
        }.getOrDefault("")
        val description = listOf("encoded", "description", "summary", "content")
            .firstNotNullOfOrNull { name ->
                item.children(name).firstOrNull()?.markup?.toString()
                    ?.takeIf(String::isNotBlank)
            }.orEmpty()
        @Suppress("DEPRECATION")
        val plainDescription = android.text.Html.fromHtml(description).toString().trim()
        Episode(item.text("title").ifBlank { "Ohne Titel" }, absolute,
            timestamp, imageUrl, plainDescription, description)
    }.distinctBy { it.audio }.sortedByDescending { it.published }
    require(episodes.isNotEmpty()) { "Der Feed enthält keine Audiofolgen." }
    return Podcast(
        address, title, channel.text("author").ifBlank {
            channel.text("managingEditor")
        }, artwork.takeIf { it.isNotBlank() }?.let {
            URL(URL(address), it).toString()
        }.orEmpty(), episodes,
    )
}

internal enum class DownloadState { NONE, ACTIVE, COMPLETE, FAILED }

internal class PodcastStore(private val context: Context) {
    companion object {
        @Volatile private var cachedPodcasts: List<Podcast>? = null
    }
    private var needsDescriptionRefresh = false
    private val file = File(context.filesDir, "podcasts.json")
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val downloads = context.getSystemService(DownloadManager::class.java)

    private val refreshPrefs = context.getSharedPreferences(
        "refresh", Context.MODE_PRIVATE)

    fun peek(): List<Podcast>? = cachedPodcasts

    fun shouldRefresh(): Boolean {
        val age = System.currentTimeMillis() - refreshPrefs.getLong("attempt", 0)
        return needsDescriptionRefresh || age < 0 || age >= 60 * 60 * 1000L
    }

    fun markRefreshAttempt() {
        refreshPrefs.edit().putLong("attempt", System.currentTimeMillis()).apply()
    }

    fun load(): List<Podcast> = runCatching {
        cachedPodcasts?.let { return it }
        if (!file.exists()) return emptyList()
        val array = JSONArray(android.util.AtomicFile(file).openRead().use {
            it.bufferedReader().readText()
        })
        (0 until array.length()).map { index ->
            val json = array.getJSONObject(index)
            val episodes = json.getJSONArray("episodes")
            Podcast(
                json.getString("feed"), json.getString("title"),
                json.optString("author"), json.optString("artwork"),
                (0 until episodes.length()).map {
                    val episode = episodes.getJSONObject(it)
                    if (!episode.has("descriptionHtml")) needsDescriptionRefresh = true
                    Episode(episode.getString("title"), episode.getString("audio"),
                        episode.optLong("published"), episode.optString("artwork"),
                        episode.optString("description"), episode.optString("descriptionHtml"))
                },
            )
        }.also { cachedPodcasts = it }
    }.getOrDefault(emptyList())

    fun save(podcasts: List<Podcast>) {
        val array = JSONArray()
        podcasts.forEach { podcast ->
            val episodes = JSONArray()
            podcast.episodes.forEach {
                episodes.put(JSONObject().put("title", it.title)
                    .put("audio", it.audio).put("published", it.published)
                    .put("artwork", it.artwork).put("description", it.description)
                    .put("descriptionHtml", it.descriptionHtml))
            }
            array.put(JSONObject().put("feed", podcast.feed)
                .put("title", podcast.title).put("author", podcast.author)
                .put("artwork", podcast.artwork).put("episodes", episodes))
        }
        android.util.AtomicFile(file).apply {
            val stream = startWrite()
            try {
                stream.write(array.toString().toByteArray())
                finishWrite(stream)
                cachedPodcasts = podcasts
                needsDescriptionRefresh = false
            } catch (error: Exception) {
                failWrite(stream)
                throw error
            }
        }
    }

    private fun key(episode: Episode) = MessageDigest.getInstance("SHA-256")
        .digest(episode.audio.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun audioFile(episode: Episode) = File(
        context.getExternalFilesDir("episodes"), "${key(episode)}.audio",
    )

    // Download IDs are not stable across backup/restore. Verify both URLs before
    // trusting a record or removing it from Android's shared download manager.
    private fun ownsDownload(cursor: android.database.Cursor, episode: Episode): Boolean {
        val remote = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI))
        val local = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
        return remote == episode.audio && local != null &&
            Uri.parse(local).scheme == "file" &&
            File(Uri.parse(local).path.orEmpty()).canonicalFile == audioFile(episode).canonicalFile
    }

    fun downloadStates(episodes: List<Episode>): Map<String, DownloadState> {
        val byId = episodes.distinctBy { it.audio }.mapNotNull { episode ->
            val id = prefs.getLong(key(episode), -1)
            if (id == -1L) null else id to episode
        }.groupBy({ it.first }, { it.second })
        val states = mutableMapOf<String, DownloadState>()
        // One batched query rather than one provider query per episode.
        byId.keys.toList().chunked(500).forEach { ids ->
            downloads.query(DownloadManager.Query().setFilterById(*ids.toLongArray()))?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                    byId[id].orEmpty().forEach { episode ->
                        if (ownsDownload(cursor, episode)) {
                            states[episode.audio] = when (cursor.getInt(cursor.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_STATUS))) {
                                DownloadManager.STATUS_SUCCESSFUL -> {
                                    val file = audioFile(episode)
                                    if (file.isFile && file.length() > 0) DownloadState.COMPLETE
                                    else DownloadState.NONE
                                }
                                DownloadManager.STATUS_FAILED -> DownloadState.FAILED
                                else -> DownloadState.ACTIVE
                            }
                        }
                    }
                }
            }
        }
        return states
    }

    fun downloadState(episode: Episode): DownloadState =
        downloadStates(listOf(episode))[episode.audio] ?: DownloadState.NONE

    fun download(episode: Episode, podcast: Podcast) {
        if (downloadState(episode) in listOf(
                DownloadState.ACTIVE, DownloadState.COMPLETE)) return
        removeDownload(episode)
        val request = DownloadManager.Request(Uri.parse(episode.audio))
            .setTitle(episode.title).setDescription(podcast.title)
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_HIDDEN)
            .setDestinationInExternalFilesDir(
                context, "episodes", "${key(episode)}.audio")
        val id = downloads.enqueue(request)
        prefs.edit().putLong(key(episode), id).apply()
    }

    fun removeDownload(episode: Episode) {
        val id = prefs.getLong(key(episode), -1)
        if (id != -1L) {
            val owned = downloads.query(DownloadManager.Query().setFilterById(id))?.use {
                it.moveToFirst() && ownsDownload(it, episode)
            } == true
            if (owned) downloads.remove(id)
        }
        audioFile(episode).delete()
        prefs.edit().remove(key(episode)).apply()
    }

    fun playbackUri(episode: Episode): Uri =
        if (downloadState(episode) == DownloadState.COMPLETE) {
            Uri.fromFile(audioFile(episode))
        } else Uri.parse(episode.audio)
}
