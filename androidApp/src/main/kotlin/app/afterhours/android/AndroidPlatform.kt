package app.afterhours.android

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.MediaRouter2
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import app.afterhours.core.CaptionEngine
import app.afterhours.core.LocalAudio
import app.afterhours.core.Paired
import app.afterhours.core.RemoteCaptions
import app.afterhours.core.RemoteVideo
import app.afterhours.core.Storage
import app.afterhours.core.Video
import app.afterhours.core.WriteBehind
import app.afterhours.ui.PickedFile
import app.afterhours.ui.Platform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.Locale
import java.util.TimeZone

/** What Android provides: Media3 to play audio, private files to keep things in, and the system's own pickers and sheets. */
class AndroidPlatform(private val app: AfterhoursApp) : Platform {
    override val name = "Android"
    override val touch = true
    override val blur = Build.VERSION.SDK_INT >= 31 && app.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true
    override val player = AndroidPlayer(app)
    private val disk = WriteBehind(FileStorage(File(app.filesDir, "afterhours")), CoroutineScope(SupervisorJob() + Dispatchers.IO))
    override val storage: Storage get() = disk
    suspend fun saveNow() = disk.flush()

    /** The window in use: pickers and other apps open from it. */
    var window: MainActivity? = null

    override fun locale(): String = Locale.getDefault().toLanguageTag()
    override fun now(): Long = System.currentTimeMillis()
    override fun utcOffsetMinutes(): Int = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
    override fun decode(bytes: ByteArray, charset: String): String? = try { String(bytes, Charset.forName(charset)) } catch (e: Exception) { null }

    private fun start(intent: Intent) {
        try {
            window?.startActivity(intent) ?: app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            // nothing here opens it
        }
    }

    override fun openUrl(url: String) = start(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    override val canShare = true
    override fun share(text: String) =
        start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_TITLE, text.substringBefore('\n')), null))

    // ---- speakers and headphones: the system's own list of them ----
    override val canChooseOutput = Build.VERSION.SDK_INT >= 30
    override fun showOutputs() {
        when {
            Build.VERSION.SDK_INT >= 34 && MediaRouter2.getInstance(app).showSystemOutputSwitcher() -> {}
            Build.VERSION.SDK_INT >= 31 -> app.sendBroadcast(Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG").setPackage("com.android.systemui").putExtra("package_name", app.packageName))
            else -> start(Intent("com.android.settings.panel.action.MEDIA_OUTPUT").putExtra("com.android.settings.panel.extra.PACKAGE_NAME", app.packageName))
        }
    }

    // ---- windows, side by side on a tablet ----
    override val canOpenWindow: Boolean get() = app.resources.configuration.smallestScreenWidthDp >= 600
    override fun openWindow(sid: String) = start(Intent(app, MainActivity::class.java).setAction(MainActivity.WINDOW).putExtra(MainActivity.SHOW, sid)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))

    /** From the left edge the page follows the finger, as on iPadOS; from the right it only gives way a little, since it's going the other way. */
    @Composable
    override fun BackGesture(enabled: Boolean, onProgress: (Float) -> Unit, onEnd: (Boolean) -> Unit) {
        val progress by rememberUpdatedState(onProgress)
        val end by rememberUpdatedState(onEnd)
        val view = LocalActivity.current?.window?.decorView
        PredictiveBackHandler(enabled) { events ->
            try {
                events.collect { e ->
                    val width = view?.width?.takeIf { it > 0 } ?: return@collect
                    progress(if (e.swipeEdge == androidx.activity.BackEventCompat.EDGE_LEFT) (e.touchX / width).coerceIn(0f, 1f) else e.progress * 0.16f)
                }
                end(true)
            } catch (e: CancellationException) {
                end(false)
                throw e
            }
        }
    }

    @Composable
    override fun SystemBars(dark: Boolean) {
        val window = LocalActivity.current?.window ?: return
        LaunchedEffect(window, dark) {
            WindowCompat.getInsetsController(window, window.decorView).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
            // before Android 10, which tints it by itself, the strip behind the buttons along the bottom has to suit them too
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 29) window.navigationBarColor = if (dark) 0x801B1B1B.toInt() else 0xE6FFFFFF.toInt()
        }
    }

    // ---- files, through the system's own pickers ----
    override suspend fun openFile(extensions: List<String>): PickedFile? {
        val uri = window?.chooseFile(if ("png" in extensions) "image/*" else "*/*") ?: return null
        return withContext(Dispatchers.IO) {
            val (called, size) = describe(uri)
            if (size > 64 shl 20) throw IOException("$called is too big to be one of those.")
            app.contentResolver.openInputStream(uri)?.use { PickedFile(called, it.readBytes()) }
        }
    }

    override suspend fun saveFile(name: String, bytes: ByteArray): Boolean {
        val uri = window?.choosePlace(name) ?: return false
        withContext(Dispatchers.IO) {
            val file = try { app.contentResolver.openOutputStream(uri, "wt") } catch (e: Exception) { app.contentResolver.openOutputStream(uri) }      // some places don't know how to replace what's there
            (file ?: throw IOException("There's no writing to $name.")).use { it.write(bytes) }
        }
        return true
    }

    override suspend fun saveImage(name: String, bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        runCatching { File(File(app.filesDir, "covers").apply { mkdirs() }, name).apply { writeBytes(bytes) }.toUri().toString() }.getOrNull()
    }

    /** Audio files chosen here stay readable after a restart, so they play from where they are. */
    override suspend fun openAudio(): List<LocalAudio> {
        val uris = window?.chooseAudio().orEmpty()
        return withContext(Dispatchers.IO) {
            uris.map { uri ->
                runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                val (name, bytes) = describe(uri)
                LocalAudio(uri.toString(), name, bytes)
            }
        }
    }

    /** A file's name and size. */
    fun describe(uri: Uri): Pair<String, Long> {
        val told = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null }
        }.getOrNull()
        return (told?.first ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Audio") to (told?.second ?: 0L)
    }

    // ---- audio files that other apps sent: they can only be read once, so they're copied ----
    private val copies = File(app.filesDir, "audio")

    suspend fun copyAudio(uris: List<Uri>): List<LocalAudio> = withContext(Dispatchers.IO) {
        copies.mkdirs()
        uris.mapNotNull { uri ->
            val (name, bytes) = describe(uri)
            val file = File(copies, "$bytes-" + name.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").takeLast(80))
            val part = File(copies, file.name + ".part")
            try {
                if (bytes == 0L || file.length() != bytes) {             // the same file, sent again, is here already
                    app.contentResolver.openInputStream(uri)!!.use { from -> part.outputStream().use { from.copyTo(it, 1 shl 16) } }
                    part.renameTo(file)
                }
                LocalAudio(file.toUri().toString(), name, file.length())
            } catch (e: Exception) {
                part.delete()                        // no room, or the other app changed its mind
                null
            }
        }
    }

    /** Deletes the copies of files that are no longer on the shelf, a day after they were made. */
    fun dropCopies(keep: Set<String>) {
        val old = System.currentTimeMillis() - 24 * 3_600_000L
        copies.listFiles()?.forEach { if (it.lastModified() < old && it.toUri().toString() !in keep) it.delete() }
    }

    // Auto captions and video podcasts, made on the computer this device is paired with (Settings › Your computer)
    private val remoteCaptions = RemoteCaptions()
    override val captions: CaptionEngine? get() = if (Paired.ready) remoteCaptions else null
    init { Video.bridge = RemoteVideo() }
}

/** Library files in the app's private storage, written safely: to a temporary file first, all the way to the disk. */
class FileStorage(private val dir: File) : Storage {
    init { dir.mkdirs() }
    private fun file(name: String) = File(dir, name.replace(UNSAFE, "_"))
    override fun read(name: String): String? = file(name).takeIf { it.exists() }?.readText()
    override fun write(name: String, text: String) {
        val target = file(name)
        val tmp = File(dir, target.name + ".tmp")
        FileOutputStream(tmp).use { it.write(text.encodeToByteArray()); it.fd.sync() }
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
    }
    override fun delete(name: String) { file(name).delete() }
    override fun list(prefix: String): List<String> = dir.list()?.filter { it.startsWith(prefix) && !it.endsWith(".tmp") }.orEmpty()
    override fun bytes(name: String): Long = file(name).length()
    private companion object { val UNSAFE = Regex("[^A-Za-z0-9._-]") }
}
