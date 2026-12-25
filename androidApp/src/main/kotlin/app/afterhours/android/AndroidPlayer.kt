package app.afterhours.android

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.afterhours.core.AudioPlayer
import app.afterhours.core.PlayItem
import app.afterhours.core.PlayerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Talks to [PlaybackService] through a Media3 controller, so playback carries on when the app is closed. The service is only started
 * once there's something to play, which keeps opening the app quick; and if Android has had to end it, the next Play starts another,
 * where the last one was.
 */
@OptIn(UnstableApi::class)
class AndroidPlayer(private val context: Context) : AudioPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    private var controller: MediaController? = null
    private var connecting = false
    private val waiting = ArrayList<(MediaController) -> Unit>()
    private var item: PlayItem? = null               // what was loaded last, for a new service to carry on with
    private var speed = 1f
    private var error: String? = null
    private val tick = Runnable { publish() }

    /** Whether any of the app's windows can be seen. The position is followed closely while one can, and now and then otherwise. */
    var watched = false
        set(value) { field = value; publish() }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish()
        override fun onPlayerErrorChanged(e: PlaybackException?) { error = e?.let(::explain) }
    }

    private fun explain(e: PlaybackException) = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Couldn’t connect. Check the connection, then press Play to try again."
        else -> "This episode’s audio couldn’t be played. The link may have changed, so try refreshing the show."
    }

    private fun onMain(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block) }

    /** Runs [block] with the service's controller, connecting to it first if need be. A new service is given what was loaded last, unless [anew]. */
    private fun ask(anew: Boolean = false, block: (MediaController) -> Unit) = onMain {
        val act = { c: MediaController -> if (!anew) refill(c); block(c) }
        val c = controller
        if (c != null) act(c) else { waiting += act; connect() }
    }

    /** Finds the service, starting it if it isn't running. The service calls this too, when Android is what started it. */
    fun connect() = onMain {
        if (controller != null || connecting) return@onMain
        connecting = true
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).setListener(object : MediaController.Listener {
            override fun onDisconnected(gone: MediaController) {
                if (controller !== gone) return
                controller = null
                main.removeCallbacks(tick)
                _state.update { it.copy(playing = false, buffering = false) }
            }
        }).buildAsync()
        future.addListener({
            connecting = false
            val c = try { future.get() } catch (e: Exception) { null }
            val asked = waiting.toList()
            waiting.clear()
            if (c != null) {
                controller = c
                c.addListener(listener)
                error = c.playerError?.let(::explain)
                asked.forEach { it(c) }
                publish()
            } else if (asked.isNotEmpty()) _state.update { it.copy(playing = false, buffering = false, error = "The player couldn’t start. Press Play to try again.") }
        }, { main.post(it) })
    }

    private fun refill(c: MediaController) {
        val last = item ?: return
        if (c.mediaItemCount > 0) return
        c.put(last, _state.value.positionMs)
        c.setPlaybackSpeed(speed)
        c.prepare()
    }

    /** Loads [item] at [ms]; a station is joined where it is now, however long it had been playing. */
    private fun MediaController.put(item: PlayItem, ms: Long) = if (ms > 0 && !item.isStation) setMediaItem(item.asMediaItem(), ms) else setMediaItem(item.asMediaItem())

    /** Notes what the service has started by itself, from Android's media controls. */
    fun adopt(item: PlayItem) = onMain { this.item = item }

    override fun load(item: PlayItem, startMs: Long, play: Boolean) = ask(anew = true) { c ->
        this.item = item
        c.put(item, startMs)
        c.prepare()
        c.playWhenReady = play
    }

    override fun play() = ask { Util.handlePlayButtonAction(it) }         // after an error it tries again, and at the end it starts over
    override fun pause() = onMain { if (controller != null || connecting) ask { it.pause() } }
    override fun seekTo(ms: Long) = ask { it.seekTo(ms.coerceAtLeast(0)) }
    override fun setSpeed(speed: Float) = onMain { this.speed = speed; if (controller != null || connecting) ask { it.setPlaybackSpeed(speed) } }

    private fun publish() {
        main.removeCallbacks(tick)
        val c = controller ?: return
        val loaded = c.currentMediaItem ?: if (item == null) null else return           // a new service, not yet given anything: what's known still stands
        val playing = !Util.shouldShowPlayButton(c)                                      // also while it's still loading, so that a tap then pauses it
        val duration = c.duration
        _state.value = PlayerState(
            id = loaded?.mediaId,
            playing = playing,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = if (duration == C.TIME_UNSET || duration < 0 || c.isCurrentMediaItemLive) 0 else duration,
            speed = c.playbackParameters.speed,
            ended = c.playbackState == Player.STATE_ENDED,
            error = error,
        )
        if (playing) main.postDelayed(tick, if (watched) 250L else 5_100L)
    }
}

private val PlayItem.isStation get() = id.startsWith("radio:")

/** An episode or a station for the service to play, and what the lock screen and the media controls say about it. */
@OptIn(UnstableApi::class)
fun PlayItem.asMediaItem(): MediaItem = MediaItem.Builder().setMediaId(id).setUri(url)
    .apply { if (url.contains("m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8) }
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(show).setIsPlayable(true).setIsBrowsable(false)
        .setMediaType(if (isStation) MediaMetadata.MEDIA_TYPE_RADIO_STATION else MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
        .setArtworkUri(image.ifBlank { null }?.toUri()).build())
    .build()
