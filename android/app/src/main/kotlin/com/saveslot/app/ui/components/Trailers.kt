package com.saveslot.app.ui.components

import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.saveslot.app.domain.model.Trailer
import com.saveslot.app.ui.theme.LocalSaveSlotColors

/**
 * The game page's trailer strip: store trailers play in the app, YouTube ones open in YouTube, and
 * a search link is always there for games no source has a trailer for.
 */
@Composable
fun TrailerSection(
    trailers: List<Trailer>,
    loading: Boolean,
    youtubeSearchUrl: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var playing by remember { mutableStateOf<Trailer?>(null) }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Eyebrow("ТРЕЙЛЕРИ", modifier = Modifier.padding(horizontal = 16.dp))
        if (trailers.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(trailers, key = { it.streamUrl ?: it.youtubeId ?: it.title }) { trailer ->
                    TrailerCard(
                        trailer = trailer,
                        onClick = {
                            when {
                                trailer.streamUrl != null -> playing = trailer
                                trailer.youtubeId != null -> context.openUrl(
                                    "https://www.youtube.com/watch?v=${trailer.youtubeId}",
                                )
                            }
                        },
                    )
                }
            }
        } else {
            InlineStatus(
                text = if (loading) "Шукаю трейлери…" else "Вбудованих трейлерів не знайдено.",
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        TextButton(
            onClick = { context.openUrl(youtubeSearchUrl) },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            Text("Шукати трейлери на YouTube")
        }
    }

    playing?.streamUrl?.let { url ->
        TrailerPlayerDialog(url = url, onDismiss = { playing = null })
    }
}

@Composable
private fun TrailerCard(trailer: Trailer, onClick: () -> Unit) {
    val colors = LocalSaveSlotColors.current
    Column(
        modifier = Modifier
            .width(260.dp)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.plastic),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = trailer.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Відтворити", tint = Color.White)
            }
        }
        Text(
            text = trailer.title.ifBlank { "Трейлер" },
            style = MaterialTheme.typography.labelMedium,
            color = colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Full-screen streaming player. The player lives exactly as long as the dialog and is released on
 * dismiss; no cache data source is configured, so nothing of the video is written to disk.
 */
@OptIn(UnstableApi::class)
@Composable
private fun TrailerPlayerDialog(url: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val player = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(
                MediaItem.Builder()
                    .setUri(url)
                    // Store URLs carry a query string, which defeats extension-based detection.
                    .setMimeType(
                        when {
                            url.contains(".m3u8") -> MimeTypes.APPLICATION_M3U8
                            url.contains(".mpd") -> MimeTypes.APPLICATION_MPD
                            else -> null
                        },
                    )
                    .build(),
            )
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        this.player = player
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(8.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Закрити", tint = Color.White)
            }
        }
    }
}

private fun android.content.Context.openUrl(url: String) {
    runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
