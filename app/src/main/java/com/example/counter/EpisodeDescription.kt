package com.example.counter

import android.text.SpannableString
import android.text.style.URLSpan
import android.util.Patterns
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import java.net.URL

@Composable
internal fun EpisodeDescription(
    episode: Episode,
    feed: String,
    modifier: Modifier = Modifier,
    error: (String) -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val onError by rememberUpdatedState(error)
    val linkColor = MaterialTheme.colorScheme.primary
    val description = remember(episode.description, episode.descriptionHtml, feed,
        uriHandler, linkColor) {
        @Suppress("DEPRECATION")
        val text = if (episode.descriptionHtml.isNotBlank()) {
            android.text.Html.fromHtml(episode.descriptionHtml)
        } else SpannableString(episode.description.ifBlank {
            "Für diese Folge ist keine Beschreibung verfügbar."
        })
        val builder = AnnotatedString.Builder(text.toString())
        val styles = TextLinkStyles(SpanStyle(color = linkColor,
            textDecoration = TextDecoration.Underline))
        fun addLink(address: String, start: Int, end: Int) {
            val url = runCatching { URL(URL(feed), address) }.getOrNull() ?: return
            if (url.protocol !in listOf("http", "https") || start >= end) return
            builder.addLink(LinkAnnotation.Url(url.toString(), styles) {
                runCatching { uriHandler.openUri(url.toString()) }.onFailure {
                    onError("Der Link konnte nicht geöffnet werden.")
                }
            }, start, end)
        }
        val spans = text.getSpans(0, text.length, URLSpan::class.java)
        spans.forEach { addLink(it.url, text.getSpanStart(it), text.getSpanEnd(it)) }
        // Also link plain URLs without replacing descriptive HTML anchor text.
        val matcher = Patterns.WEB_URL.matcher(text)
        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            if (spans.none { text.getSpanStart(it) < end && text.getSpanEnd(it) > start }) {
                val address = matcher.group()
                addLink(if (address.contains("://")) address else "https://$address", start, end)
            }
        }
        builder.toAnnotatedString()
    }
    Text(description, modifier = modifier)
}
