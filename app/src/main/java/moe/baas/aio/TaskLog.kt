package moe.baas.aio

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Live task log and rotating journal. Entries are immutable once published. */
internal object TaskLog {
    const val WINDOW = 300
    private val session = UUID.randomUUID().toString()
    private val live = ArrayDeque<JSONObject>()
    private val sequence = MutableStateFlow(0L)
    val updates = sequence.asStateFlow()
    data class Window(val entries: List<JSONObject>, val sequence: Long, val generation: Long = 0)
    @Volatile private var generation = 0L
    @Volatile private var directory: File? = null
    private val worker by lazy {
        Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "baas-task-log").apply { isDaemon = true } }
    }
    private class LogLine(val entry: JSONObject) {
        val bytes = (entry.toString() + "\n").toByteArray(Charsets.UTF_8)
    }
    private val pending = ArrayDeque<LogLine>()
    private var pendingBytes = 0
    private var dropped = 0
    private var scheduled = false
    private const val FILE_BYTES = 5 * 1024 * 1024L
    private fun ArrayDeque<JSONObject>.keep(entry: JSONObject) {
        addLast(entry)
        if (size > WINDOW) removeFirst()
    }

    // Built lazily on the log worker, then updated by that same worker. No full-history cache.
    private var history: History? = null
    private class History {
        private val levels = Array(5) { ArrayDeque<JSONObject>() }
        private var sequence = 0L
        fun add(entry: JSONObject) {
            if (entry.optString("session") == session) sequence = maxOf(sequence, entry.optLong("sequence"))
            val level = entry.optInt("level", 1).coerceIn(0, 4)
            levels[0].keep(entry)
            if (level != 0) levels[level].keep(entry)
        }
        fun window(level: Int) = Window(levels[level].toList(), sequence, generation)
    }

    fun attach(root: File) = synchronized(pending) {
        if (directory == null) {
            directory = File(root, "logs")
            if (pending.isNotEmpty()) worker.execute(::drain)
        }
    }

    @Synchronized fun recent(after: Long = 0L): List<JSONObject> =
        live.takeLast((sequence.value - after).coerceIn(0L, live.size.toLong()).toInt())

    @Synchronized fun append(level: Int, message: String) {
        val next = sequence.value + 1
        val entry = JSONObject().put("level", level).put("message", message)
            .put("timeMs", System.currentTimeMillis()).put("session", session).put("sequence", next)
        val line = LogLine(entry)
        synchronized(pending) {
            pending.addLast(line); pendingBytes += line.bytes.size
            // Bound memory even if storage is stalled; never block a workflow on log I/O.
            while (pendingBytes > 1024 * 1024) { pendingBytes -= pending.removeFirst().bytes.size; dropped++ }
            if (!scheduled) { scheduled = true; worker.schedule(::drain, 500, TimeUnit.MILLISECONDS) }
        }
        live.keep(entry)
        sequence.value = next
    }

    fun flush() { worker.execute(::drain) }

    // Only the log worker touches archive files, including readers and rotation.
    private fun drain() {
        val root = directory ?: return
        val batch = synchronized(pending) {
            val items = pending.toMutableList()
            if (dropped > 0) items.add(0, LogLine(JSONObject().put("timeMs", System.currentTimeMillis())
                .put("level", 2).put("message", "Log buffer overflow: skipped $dropped entries")))
            pending.clear(); pendingBytes = 0; dropped = 0; scheduled = false
            items
        }
        if (batch.isEmpty()) return
        var output: OutputStream? = null
        try {
            check(root.isDirectory || root.mkdirs()) { "Cannot create task log directory" }
            val file = File(root, "task.jsonl")
            val previous = File(root, "task.previous.jsonl")
            var size = file.length()
            for (line in batch) {
                val bytes = line.bytes
                if (size + bytes.size + 1 > FILE_BYTES) {
                    output?.close(); output = null
                    check(!previous.exists() || previous.delete()) { "Cannot remove old task log" }
                    check(!file.exists() || file.renameTo(previous)) { "Cannot rotate task log" }
                    history = null; generation++
                    size = 0
                }
                if (output == null) {
                    val unfinished = size > 0 && RandomAccessFile(file, "r").use { it.seek(size - 1); it.read() != 10 }
                    output = FileOutputStream(file, true).buffered(64 * 1024)
                    if (unfinished) { output.write(10); size++ }
                }
                output.write(bytes); size += bytes.size
                history?.add(line.entry)
            }
        } catch (error: Exception) {
            history = null; generation++
            Log.w("BaasTaskLog", "Cannot persist task history", error)
        } finally {
            try { output?.close() } catch (error: Exception) {
                history = null; generation++
                Log.w("BaasTaskLog", "Cannot flush task history", error)
            }
        }
    }

    private fun files(): List<File> = directory?.let { root ->
        listOf(File(root, "task.previous.jsonl"), File(root, "task.jsonl")).filter { it.isFile }
    }.orEmpty()

    private fun matches(entry: JSONObject, query: String, level: Int) =
        (level == 0 || entry.optInt("level", 1).coerceIn(0, 4) == level) &&
            entry.optString("message").contains(query, ignoreCase = true)

    private fun readEntries(accept: (JSONObject) -> Unit) {
        val archives = files()
        // APKs predating the journal only saved the last run. Never revive it on a search miss.
        if (archives.isEmpty() && sequence.value == 0L) {
            val report = File(directory?.parentFile ?: return, "task-report.json")
            val log = report.takeIf { it.isFile }?.let {
                runCatching { JSONObject(it.readText()).optJSONArray("log") }.getOrNull()
            } ?: return
            for (i in 0 until log.length()) log.optJSONObject(i)?.let(accept)
        }
        for (file in archives) file.useLines { lines -> lines.forEach { line ->
            val entry = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
            accept(entry)
        } }
    }

    private fun archive(query: String, level: Int): Window = worker.submit<Window> {
        drain()
        if (query.isEmpty()) {
            val cached = history ?: History().also { loaded ->
                readEntries(loaded::add)
                history = loaded
            }
            return@submit cached.window(level)
        }
        val tail = ArrayDeque<JSONObject>()
        var sequence = 0L
        readEntries { entry ->
            if (entry.optString("session") == session) sequence = maxOf(sequence, entry.optLong("sequence"))
            if (matches(entry, query, level)) tail.keep(entry)
        }
        Window(tail.toList(), sequence, generation)
    }.get()

    /** Reuse a window for the same filter until rotation or a gap in the live ring. */
    fun tail(query: String, level: Int, previous: Window? = null): Window {
        val cached = previous?.takeIf { it.generation == generation }
        val incoming = recent(cached?.sequence ?: 0L)
        val first = incoming.firstOrNull()?.optLong("sequence") ?: 0L
        val base = cached?.takeIf { first <= it.sequence + 1 }
            ?: runCatching { archive(query, level) }.getOrElse { Window(emptyList(), 0) }
        val last = incoming.lastOrNull()?.optLong("sequence") ?: 0L
        if (last <= base.sequence) return base
        val tail = ArrayDeque(base.entries)
        for (entry in incoming) {
            if (entry.optLong("sequence") > base.sequence && matches(entry, query, level)) tail.keep(entry)
        }
        return Window(tail.toList(), last, base.generation)
    }

    fun exportTo(output: OutputStream) {
        // Snapshot at most 10 MiB locally; a slow document provider never holds up the log writer.
        val snapshot = worker.submit<List<ByteArray>> { drain(); files().map { it.readBytes() } }.get()
        snapshot.forEach { bytes ->
            output.write(bytes)
            if (bytes.isNotEmpty() && bytes.last() != 10.toByte()) output.write(10)
        }
    }
}
