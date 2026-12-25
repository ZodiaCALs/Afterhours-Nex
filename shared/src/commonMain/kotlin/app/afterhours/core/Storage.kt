package app.afterhours.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where the library is kept; each platform supplies one. */
interface Storage {
    fun read(name: String): String?
    fun write(name: String, text: String)
    /** The same, for text that takes work to put together: storage that writes later only asks for it then. */
    fun write(name: String, text: () -> String) = write(name, text())
    fun delete(name: String)
    fun list(prefix: String): List<String> = emptyList()
    /** How much space a stored file takes. */
    fun bytes(name: String): Long = read(name)?.encodeToByteArray()?.size?.toLong() ?: 0L
}

/**
 * Storage that writes in the background, so nothing on screen ever waits for the disk. What's written can be read back
 * straight away; the disk gets only the newest version of each file, at most once every [quietMs]. Call [flush] before the app goes away.
 */
class WriteBehind(private val disk: Storage, scope: CoroutineScope, private val quietMs: Long = 400) : Storage {
    private class Change(val text: (() -> String)?)                   // no text: the file is to be deleted
    private val waiting = MutableStateFlow<Map<String, Change>>(emptyMap())
    private val bell = Channel<Unit>(Channel.CONFLATED)
    private val writer = Mutex()                                      // one flush at a time, so versions reach the disk in order

    init { scope.launch { for (ring in bell) { delay(quietMs); flush() } } }

    private fun change(name: String, c: Change) { waiting.update { it + (name to c) }; bell.trySend(Unit) }

    override fun read(name: String): String? { val c = waiting.value[name] ?: return disk.read(name); return c.text?.invoke() }
    override fun write(name: String, text: String) = change(name, Change { text })
    override fun write(name: String, text: () -> String) = change(name, Change(text))
    override fun delete(name: String) = change(name, Change(null))

    override fun list(prefix: String): List<String> {
        val now = waiting.value.filterKeys { it.startsWith(prefix) }
        return disk.list(prefix).filter { it !in now } + now.filterValues { it.text != null }.keys
    }

    override fun bytes(name: String): Long = if (name in waiting.value) super.bytes(name) else disk.bytes(name)

    /** Writes everything that's waiting, now. A file that can't be written stays waiting, and is tried again with the next change. */
    suspend fun flush() = writer.withLock {
        for ((name, c) in waiting.value) {
            try {
                if (c.text == null) disk.delete(name) else disk.write(name, c.text.invoke())
                waiting.update { if (it[name] === c) it - name else it }      // a newer version, if there is one, still waits
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Afterhours: couldn’t save $name (${e.message})")
            }
        }
    }
}
