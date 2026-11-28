package com.example.counter

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONObject
import java.io.File

/** Position keys use the original audio URL, also when playing a local download. */
internal class PlaybackHistory(context: Context) {
    private val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)

    fun position(id: String) = prefs.getLong("position:$id", 0).coerceAtLeast(0)

    fun duration(id: String) = prefs.getLong("duration:$id", 0).coerceAtLeast(0)
    fun heard(id: String) = prefs.getBoolean("heard:$id", false)
    fun bookmarked(id: String) = prefs.getBoolean("bookmark:$id", false)
    fun markHeard(id: String, value: Boolean) {
        prefs.edit().putBoolean("heard:$id", value).apply()
    }
    fun bookmark(id: String, value: Boolean) {
        prefs.edit().putBoolean("bookmark:$id", value).apply()
    }
    fun listen(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)
    fun unlisten(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    fun clearCurrent() {
        // Finish persisting the dismissal before acknowledging the stop command.
        prefs.edit().remove("last").commit()
    }

    fun save(item: MediaItem, position: Long, completed: Boolean = false,
        duration: Long = 0) {
        if (item.mediaId.isBlank()) return
        val json = JSONObject()
            .put("id", item.mediaId)
            .put("uri", item.localConfiguration?.uri?.toString() ?: item.mediaId)
            .put("title", item.mediaMetadata.title?.toString().orEmpty())
            .put("artist", item.mediaMetadata.artist?.toString().orEmpty())
            .put("artwork", item.mediaMetadata.artworkUri?.toString().orEmpty())
        val editor = prefs.edit()
        if (duration > 0) editor.putLong("duration:${item.mediaId}", duration)
        if (completed) editor.putBoolean("heard:${item.mediaId}", true)
        editor.putLong("position:${item.mediaId}", if (completed) 0 else position.coerceAtLeast(0))
            .putString("last", json.toString()).apply()
    }

    fun lastItem(): MediaItem? = runCatching {
        val json = JSONObject(prefs.getString("last", null) ?: return null)
        val id = json.getString("id")
        var uri = Uri.parse(json.getString("uri"))
        if (uri.scheme == "file" && !File(uri.path.orEmpty()).exists()) {
            uri = Uri.parse(id)
        }
        MediaItem.Builder().setMediaId(id).setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder()
                .setTitle(json.getString("title"))
                .setArtist(json.getString("artist"))
                .setArtworkUri(json.optString("artwork").takeIf { it.isNotBlank() }
                    ?.let(Uri::parse)).build())
            .build()
    }.getOrNull()
}
