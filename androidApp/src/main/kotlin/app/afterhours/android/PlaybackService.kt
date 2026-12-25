package app.afterhours.android

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.content.IntentCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.afterhours.core.AppInfo
import app.afterhours.core.Video
import app.afterhours.core.art
import app.afterhours.core.tr
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Collections

/** Plays in the background, with lock-screen, notification, headphone and car controls. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val core = afterhours.core                   // there even when Android starts only this, so where the listener is still gets noted
        // Podcast links often redirect through trackers, sometimes from http to https.
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("AfterhoursNex/${AppInfo.VERSION} (Android podcast player)")
        // Embedded pictures aren't needed (they can be megabytes), and files with no index of their own can still be moved about in.
        val formats = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true).setMp3ExtractorFlags(Mp3Extractor.FLAG_DISABLE_ID3_METADATA)
        // Only sound is played, so nothing is ever set up for pictures, and those of a video are let go of as they come in.
        val files = DefaultMediaSourceFactory(DefaultDataSource.Factory(this) { SameFile(http.createDataSource()) }, formats)
            .setLoadErrorHandlingPolicy(Patience)
            .setLoadOnlySelectedTracks(true)
        val sound = RenderersFactory { handler, _, audio, _, _ -> arrayOf(MediaCodecAudioRenderer(this, MediaCodecSelector.DEFAULT, handler, audio)) }
        val player = ExoPlayer.Builder(this, sound)
            .setMediaSourceFactory(files)
            .setLoadControl(Ahead())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(15_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        player.setPlaybackSpeed(core.library.settings.value.speed)
        val skips = listOf(
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15).setPlayerCommand(Player.COMMAND_SEEK_BACK).setDisplayName(tr("Back 15 seconds")).build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30).setPlayerCommand(Player.COMMAND_SEEK_FORWARD).setDisplayName(tr("Forward 30 seconds")).build(),
        )
        player.addListener(object : Player.Listener {
            /** A station that was paused for too long has gone on without it, so it's joined again where it is now. */
            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { player.seekToDefaultPosition(); player.prepare() }
            }

            /** Android's media controls show the skip buttons only while they'd do something. */
            override fun onEvents(player: Player, events: Player.Events) {
                if (!events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_AVAILABLE_COMMANDS_CHANGED)) return
                session?.run { val now = if (player.skippable) skips else emptyList(); if (mediaButtonPreferences != now) setMediaButtonPreferences(now) }
            }
        })
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).setChannelName(R.string.playing).build().apply { setSmallIcon(R.drawable.ic_playing) })
        val open = Intent(this, MainActivity::class.java).setAction(MainActivity.PLAYING).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        session = MediaSession.Builder(this, player)
            .setCallback(Rules())
            .setSessionActivity(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setMediaButtonPreferences(skips)
            .setBitmapLoader(CacheBitmapLoader(ShelfCovers(this, core.work)))
            .build()
        afterhours.platform.player.connect()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * Before Android 12, any button on headphones starts this service while nothing is loaded, and Android ends the app unless that puts
     * up a notification within seconds. Play has the media controls to show, once it has found its episode. This keeps their place until
     * then, and is gone at once for the other buttons, which have nothing to do yet.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val key = intent?.takeIf { Build.VERSION.SDK_INT < Build.VERSION_CODES.S && session?.player?.mediaItemCount == 0 }?.key
        if (key != null) {
            val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            Util.ensureNotificationChannel(getSystemService(NotificationManager::class.java), channel, getString(R.string.playing))
            val sign = Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_playing).setVisibility(Notification.VISIBILITY_SECRET).build()
            startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, sign)
        }
        super.onStartCommand(intent, flags, startId)
        if (key != null && !(key.keyCode in PLAY && canCarryOn)) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        return START_NOT_STICKY                      // once Android has ended the app to have its memory, starting it again by itself would bring nothing back
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private inner class Rules : MediaSession.Callback {
        /** Any app may press Play, but only this one and Android itself choose what's played. */
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            if (controller.packageName == packageName || controller.isTrusted) return super.onConnect(session, controller)
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller).setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                .buildUpon().remove(Player.COMMAND_SET_MEDIA_ITEM).remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).build()).build()
        }

        /** "Next" and "previous" on headphones and in cars skip a little way, which suits talk better than changing episode. */
        override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
            val key = intent.key ?: return false
            val skip = when (key.keyCode) { KeyEvent.KEYCODE_MEDIA_NEXT -> session.player::seekForward; KeyEvent.KEYCODE_MEDIA_PREVIOUS -> session.player::seekBack; else -> return false }
            if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0 && session.player.skippable) skip()
            return true
        }

        /** Play was pressed on headphones or in Android's media controls with the app closed: the last episode or station carries on. */
        override fun onPlaybackResumption(session: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val core = afterhours.core
            return core.work.later {
                core.library.ready.first { it }
                val ep = core.library.lineup().now?.takeUnless { Video.handles(it.url) } ?: throw UnsupportedOperationException("Nothing to carry on with.")
                val item = core.playback.itemFor(ep)
                if (isForPlayback) afterhours.platform.player.adopt(item)
                MediaSession.MediaItemsWithStartPosition(listOf(item.asMediaItem()), 0, core.playback.placeOf(ep).takeIf { it > 0 } ?: C.TIME_UNSET)
            }
        }
    }
}

/** Whether what's on can be skipped through. An episode can, even before it has loaded; most live stations can't. */
private val Player.skippable get() = currentMediaItem?.mediaMetadata?.mediaType != MediaMetadata.MEDIA_TYPE_RADIO_STATION || isCommandAvailable(Player.COMMAND_SEEK_BACK)

/** The button that was pressed, on headphones or in a car. */
private val Intent.key: KeyEvent? get() = IntentCompat.getParcelableExtra(this, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
private val PLAY = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)

/** Whether there's something for Play to carry on with while the app is closed. A video needs its window. */
private val Context.canCarryOn: Boolean get() = afterhours.core.library.lineup().now?.let { !Video.handles(it.url) } == true

/** Starts [PlaybackService] when Play is pressed on headphones or in Android's media controls, if there's something to carry on with. */
@OptIn(UnstableApi::class)
class PlayButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean = context.canCarryOn
}

/**
 * Asks for the rest of an episode where its link led the first time. Many podcasts have adverts put in as they're sent, so asking the
 * link itself again, after a skip or a lost connection, could bring a file whose minutes don't line up with the one that was playing.
 */
@OptIn(UnstableApi::class)
private class SameFile(private val web: HttpDataSource) : HttpDataSource by web {
    override fun open(dataSpec: DataSpec): Long {
        val link = dataSpec.uri
        val known = led[link] ?: return web.open(dataSpec).also { web.uri?.let { end -> if (end != link) led[link] = end } }
        return try {
            web.open(dataSpec.withUri(known))
        } catch (e: IOException) {
            led.remove(link)
            if (e !is HttpDataSource.InvalidResponseCodeException) throw e           // the connection's at fault: it's tried again in a moment
            web.close()
            open(dataSpec)                           // that address has expired: start from the link again
        }
    }

    private companion object {
        /** Where the last few links led. */
        val led: MutableMap<Uri, Uri> = Collections.synchronizedMap(object : LinkedHashMap<Uri, Uri>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uri, Uri>?) = size > 12
        })
    }
}

/**
 * Fetches several minutes in one go, and then the Wi-Fi can rest until only one is left; that also carries a listener through a tunnel.
 * The last moments are kept, so going back 15 seconds is instant. Of a video it's never more than a minute ahead: the pictures have to be
 * fetched along with the sound, and minutes of them would use up a data plan for nothing.
 */
@OptIn(UnstableApi::class)
private class Ahead : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), LEAST, LEAST, 480_000, 480_000, 1_000, 1_000, 2_500, 2_500, C.LENGTH_UNSET, true, true, 45_000, true,
) {
    private var video = false

    override fun onTracksSelected(now: LoadControl.Parameters, tracks: TrackGroupArray, played: Array<ExoTrackSelection?>) {
        video = (0 until tracks.length).any { tracks[it].type == C.TRACK_TYPE_VIDEO }
        super.onTracksSelected(now, tracks, played)
    }

    override fun shouldContinueLoading(now: LoadControl.Parameters): Boolean = super.shouldContinueLoading(now) && !(video && now.bufferedDurationUs > LEAST * 1_000L)

    private companion object { const val LEAST = 60_000 }
}

/** Gives up at once on a link that's gone, and is patient with a connection that comes and goes. */
@OptIn(UnstableApi::class)
private object Patience : DefaultLoadErrorHandlingPolicy(6) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val answer = (loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return if (answer != null && answer in 400..499 && answer != 408 && answer != 429) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
    }
}

/** Covers for the lock screen and the media controls, from those the app has already downloaded; the show's, when an episode's own can't be had. */
@OptIn(UnstableApi::class)
private class ShelfCovers(private val context: Context, private val scope: CoroutineScope) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = Util.isBitmapFactorySupportedMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        scope.later { BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IllegalArgumentException("Not a picture.") }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = scope.later {
        val core = context.afterhours.core
        picture(uri.toString()) ?: core.playback.current.value?.let { core.library.show(it.sid)?.art }?.let { picture(it) } ?: throw IOException("The picture can't be had.")
    }

    private suspend fun picture(url: String): Bitmap? =
        SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(url).size(640).allowHardware(false).build()).image?.toBitmap()
}

/** Runs [block] in this scope, for callers that wait with Guava's futures. */
private fun <T : Any> CoroutineScope.later(block: suspend () -> T): ListenableFuture<T> {
    val answer = SettableFuture.create<T>()
    launch { try { answer.set(block()) } catch (e: Throwable) { answer.setException(e) } }
    return answer
}
