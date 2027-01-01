package com.vladimir.messenger.ui.components

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.media3.common.PlaybackException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.net.Uri
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.vladimir.messenger.R
import java.io.File

/** Posters only (no decoder stays open). Sized in KiB. */
private val videoNotePosters = object : LruCache<String, Bitmap>(8 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
}
private const val POSTER_PX = 480

private fun loadVideoNotePoster(file: File): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        if (Build.VERSION.SDK_INT >= 27) {
            retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, POSTER_PX, POSTER_PX)
        } else {
            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                val scale = POSTER_PX.toFloat() / maxOf(full.width, full.height)
                if (scale >= 1f) full else Bitmap.createScaledBitmap(
                    full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true,
                )
            }
        }
    } catch (error: Exception) {
        android.util.Log.w("VideoNoteBubble", "Video note poster failed", error)
        null
    } finally {
        runCatching { retriever.release() }
    }
}

/**
 * Circular video-note bubble; tap expands and plays once, then returns to its compact circle.
 * A chat full of notes shows posters only: ExoPlayer exists from the tap until the end.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoNoteBubble(file: File, modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null) {
    var armed by remember(file.absolutePath) { mutableStateOf(false) }
    val bubbleSize by animateDpAsState(
        targetValue = if (armed) 300.dp else 220.dp,
        label = "video-note-size",
    )
    val sized = modifier.size(bubbleSize).clip(CircleShape)
    if (armed) {
        VideoNotePlayback(file, sized, onLongPress, onFinished = { armed = false })
    } else {
        val key = remember(file.absolutePath) { "${file.absolutePath}|${file.lastModified()}" }
        var poster by remember(key) { mutableStateOf(videoNotePosters.get(key)) }
        LaunchedEffect(key) {
            if (poster == null) {
                poster = withContext(Dispatchers.IO) { loadVideoNotePoster(file) }
                    ?.also { videoNotePosters.put(key, it) }
            }
        }
        Box(
            modifier = sized
                .background(Color.Black)
                .combinedClickable(onClick = { armed = true }, onLongClick = { onLongPress?.invoke() }),
            contentAlignment = Alignment.Center,
        ) {
            poster?.let {
                Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            VideoNotePlayOverlay()
        }
    }
}

@Composable
private fun VideoNotePlayOverlay() {
    Box(
        Modifier.fillMaxSize().clip(CircleShape).background(Color.Black.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.PlayArrow,
            contentDescription = stringResource(R.string.video_note_title),
            tint = Color.White,
            modifier = Modifier.size(56.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoNotePlayback(file: File, modifier: Modifier, onLongPress: (() -> Unit)?, onFinished: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val finished by rememberUpdatedState(onFinished)
    val player = remember(file.absolutePath) { ExoPlayer.Builder(context).build() }
    var playing by remember(player) { mutableStateOf(false) }
    DisposableEffect(player, owner) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(playbackState: Int) {
                // One-shot: after the final frame return to the poster and free the decoder.
                if (playbackState == Player.STATE_ENDED) finished()
            }
            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.w("VideoNoteBubble", "Video note playback failed", error)
                finished()
            }
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) player.pause()
        }
        player.addListener(listener)
        owner.lifecycle.addObserver(observer)
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.play()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    Box(
        modifier = modifier.combinedClickable(
            onClick = { if (player.isPlaying) player.pause() else player.play() },
            onLongClick = { onLongPress?.invoke() },
        ),
        contentAlignment = Alignment.Center,
    ) {
        StoryVideoSurface(player, circle = true, modifier = Modifier.fillMaxSize())
        if (!playing) {
            VideoNotePlayOverlay()
        } else {
            Icon(
                imageVector = Icons.Filled.Pause,
                contentDescription = stringResource(R.string.video_note_pause),
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp).size(24.dp),
            )
        }
    }
}
