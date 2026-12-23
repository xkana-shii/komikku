package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat

/** Plays the music of the selected page, switching tracks as the reader moves through them. */
@OptIn(UnstableApi::class)
class ReaderMusicPlayer(
    private val context: Context,
    private val scope: CoroutineScope,
    // KNS --> the chapters of a merged entry come from different sources
    private val sourceOf: suspend (ReaderChapter) -> HttpSource?,
    // KNS <--
) {

    private var player: ExoPlayer? = null

    private var selectedPage: ReaderPage? = null
    private var currentTrack: String? = null
    private var loadJob: Job? = null
    private var paused = false
    private var fadeJob: Job? = null

    // Tracks resolved ahead of the page that starts them, so the switch doesn't wait on the source
    private val resolved = mutableMapOf<String, Deferred<RemoteTrack?>>()

    var enabled = true
        set(value) {
            field = value
            val page = selectedPage
            if (value && page != null) onPageSelected(page) else stop()
        }

    fun onPageSelected(page: ReaderPage) {
        if (page is InsertPage) return
        selectedPage = page
        if (!enabled) return
        prefetchNextTrack(page)
        val track = page.musicKey
        // Downloaded archives name their tracks the same in every chapter
        val trackId = track?.let { if (page.musicStream != null) "${page.chapter.chapter.id}/$it" else it }
        if (trackId == currentTrack) return
        currentTrack = trackId
        loadJob?.cancel()
        if (track == null) {
            fadeOut()
            return
        }
        loadJob = scope.launch {
            val mediaSource = createMediaSource(page, track)
            if (mediaSource == null) {
                fadeOut()
                return@launch
            }
            fadeOut().join()
            val activePlayer = player ?: createPlayer().also { player = it }
            activePlayer.setMediaSource(mediaSource)
            activePlayer.prepare()
            if (!paused) activePlayer.play()
            fadeTo(1f)
        }
    }

    fun onTransitionSelected() {
        selectedPage = null
        stop()
    }

    fun pause() {
        paused = true
        player?.pause()
    }

    fun resume() {
        paused = false
        if (currentTrack != null) player?.play()
    }

    fun release() {
        loadJob?.cancel()
        resolved.values.forEach { it.cancel() }
        player?.release()
        player = null
    }

    private fun stop() {
        currentTrack = null
        loadJob?.cancel()
        fadeOut()
    }

    private fun createPlayer(): ExoPlayer {
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        return ExoPlayer.Builder(context)
            .setAudioAttributes(attributes, true)
            .build()
    }

    private suspend fun createMediaSource(page: ReaderPage, track: String): MediaSource? {
        val musicStream = page.musicStream
        val (factory: DataSource.Factory, uri) = when {
            musicStream != null -> StreamDataSource.Factory(musicStream) to track
            track.isLocal() -> DefaultDataSource.Factory(context) to track
            else -> {
                val remote = try {
                    resolve(page).await()
                    // KNS --> an extension's own cancellation or Error fails this track, not the reader
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    // KNS <--
                    logcat(LogPriority.ERROR, e) { "Failed to get the music of page ${page.number}" }
                    return null
                } finally {
                    resolved.remove(track)
                }
                if (remote == null) return null
                val okHttp = OkHttpDataSource.Factory(remote.source.client)
                    .setDefaultRequestProperties(remote.request.headers.toMap())
                okHttp to remote.request.url.toString()
            }
        }
        return DefaultMediaSourceFactory(factory).createMediaSource(MediaItem.fromUri(uri))
    }

    private class RemoteTrack(val source: HttpSource, val request: Request)

    private fun resolve(page: ReaderPage): Deferred<RemoteTrack?> {
        return resolved.getOrPut(page.musicKey!!) {
            scope.async(Dispatchers.IO) {
                sourceOf(page.chapter)?.let { RemoteTrack(it, it.getMusicRequest(page)) }
            }
        }
    }

    private fun prefetchNextTrack(page: ReaderPage) {
        if (page.musicStream != null) return
        val pages = page.chapter.pages ?: return
        val nextTrack = pages.drop(page.index + 1)
            .take(PREFETCH_PAGES)
            .firstOrNull { it.musicKey != null && it.musicKey != page.musicKey }
            ?: return
        if (nextTrack.musicKey!!.isLocal()) return
        resolve(nextTrack)
    }

    private fun fadeOut(): Job {
        return fadeTo(0f).also { job ->
            job.invokeOnCompletion { if (it == null) player?.stop() }
        }
    }

    private fun fadeTo(target: Float): Job {
        fadeJob?.cancel()
        return scope.launch {
            val activePlayer = player ?: return@launch
            val start = activePlayer.volume
            for (step in 1..FADE_STEPS) {
                activePlayer.volume = start + (target - start) * step / FADE_STEPS
                delay(FADE_MS / FADE_STEPS)
            }
        }.also { fadeJob = it }
    }

    private fun String.isLocal() = startsWith("file:") || startsWith("content:")

    private companion object {
        const val PREFETCH_PAGES = 3
        const val FADE_STEPS = 10
        const val FADE_MS = 400L
    }
}
