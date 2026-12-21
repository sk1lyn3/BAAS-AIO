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
    const val WINDOW = 1000
    private val session = UUID.randomUUID().toString()
    private val live = ArrayDeque<LogLine>()
    private val sequence = MutableStateFlow(0L)
    val updates = sequence.asStateFlow()
    data class Window(val groups: List<LogHistory.Group>, val sequence: Long, val count: Int)
    @Volatile private var directory: File? = null
    private val worker by lazy {
        Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "baas-task-log").apply { isDaemon = true } }
    }
    private class LogLine(val entry: JSONObject, val section: LogSection? = null) {
        val bytes = (entry.toString() + "\n").toByteArray(Charsets.UTF_8)
        // Only the first real record of a section needs the snapshot. Repeat it on rotation.
        fun withSection(): ByteArray {
            val copy = JSONObject(entry, entry.keys().asSequence().toList().toTypedArray())
            return (copy.put("section", section?.json() ?: JSONObject.NULL).toString() + "\n").toByteArray()
        }
    }
    private val pending = ArrayDeque<LogLine>()
    private var pendingBytes = 0
    private var dropped = 0
    private var scheduled = false
    private const val FILE_BYTES = 5 * 1024 * 1024L
    private var writtenSection: LogSection? = null
    private var history: LogHistory? = null

    fun releaseHistory() { worker.execute { history = null } }

    fun attach(root: File) = synchronized(pending) {
        if (directory == null) {
            directory = File(root, "logs")
            if (pending.isNotEmpty()) worker.execute(::drain)
        }
    }

    @Synchronized fun recent(after: Long = 0L): List<JSONObject> =
        live.takeLast((sequence.value - after).coerceIn(0L, live.size.toLong()).toInt()).map { it.entry }

    @Synchronized fun append(level: Int, message: String, section: LogSection?) {
        val next = sequence.value + 1
        val entry = JSONObject().put("level", level).put("message", message)
            .put("timeMs", System.currentTimeMillis()).put("session", session).put("sequence", next)
        val line = LogLine(entry, section)
        synchronized(pending) {
            pending.addLast(line); pendingBytes += line.bytes.size
            // Bound memory even if storage is stalled; never block a workflow on log I/O.
            while (pendingBytes > 1024 * 1024) { pendingBytes -= pending.removeFirst().bytes.size; dropped++ }
            if (!scheduled) { scheduled = true; worker.schedule(::drain, 500, TimeUnit.MILLISECONDS) }
        }
        live.addLast(line)
        if (live.size > WINDOW) live.removeFirst()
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
                var bytes = if (size == 0L || line.section !== writtenSection) line.withSection() else line.bytes
                if (size + bytes.size + 1 > FILE_BYTES) {
                    output?.close(); output = null
                    check(!previous.exists() || previous.delete()) { "Cannot remove old task log" }
                    check(!file.exists() || file.renameTo(previous)) { "Cannot rotate task log" }
                    history = null
                    size = 0
                    bytes = line.withSection()
                }
                if (output == null) {
                    val unfinished = size > 0 && RandomAccessFile(file, "r").use { it.seek(size - 1); it.read() != 10 }
                    output = FileOutputStream(file, true).buffered(64 * 1024)
                    if (unfinished) { output.write(10); size++ }
                }
                output.write(bytes); size += bytes.size
                writtenSection = line.section
                history?.let { if (line.entry.optLong("sequence", Long.MAX_VALUE) > it.sequence) it.add(line.entry, line.section) }
            }
        } catch (error: Exception) {
            history = null
            Log.w("BaasTaskLog", "Cannot persist task history", error)
        } finally {
            try { output?.close() } catch (error: Exception) {
                history = null
                Log.w("BaasTaskLog", "Cannot flush task history", error)
            }
        }
    }

    private fun files(): List<File> = directory?.let { root ->
        listOf(File(root, "task.previous.jsonl"), File(root, "task.jsonl")).filter { it.isFile }
    }.orEmpty()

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

    private fun load(context: android.content.Context?) = LogHistory(context, session).also { index ->
        try {
            readEntries(index::read)
            history = index
        } catch (e: java.io.IOException) {
            Log.w("BaasTaskLog", "Cannot read task history", e)
        }
    }

    // Show a complete recent window first. Start at a known boundary so the oldest visible
    // row still has its real owner. A short file after rotation falls back to both journals.
    private fun recentWindow(context: android.content.Context?): Window? {
        val file = files().lastOrNull() ?: return null
        val text = RandomAccessFile(file, "r").use { input ->
            val size = minOf(512 * 1024L, input.length()).toInt()
            input.seek(input.length() - size)
            String(ByteArray(size).also(input::readFully), Charsets.UTF_8)
        }
        var from = text.length
        repeat(WINDOW + 1) {
            from = text.lastIndexOf('\n', from - 1)
            if (from < 0) return null
        }
        val marker = maxOf(text.lastIndexOf("\"section\":", from), text.lastIndexOf("\"message\":\"Managed profile: ", from))
        val start = text.lastIndexOf('\n', marker) + 1
        if (start == 0) return null
        val index = LogHistory(context, session)
        text.substring(start).lineSequence().forEach { line ->
            if (line.isNotBlank()) runCatching { JSONObject(line) }.getOrNull()?.let(index::read)
        }
        return index.window("", 0, emptySet()).takeIf { it.count == WINDOW }
    }

    /** The writer and the journal reader share a single ordered stream, including filter changes. */
    fun tail(query: String, level: Int, expanded: Set<LogSection> = emptySet(),
             context: android.content.Context? = null): Window = worker.submit<Window> {
        drain()
        if (history == null && level == 0 && query.isBlank()) {
            val recent = try { recentWindow(context) } catch (_: java.io.IOException) { null }
            recent?.let { window ->
                worker.execute { if (history == null) load(context) }
                return@submit window
            }
        }
        val index = history ?: load(context)
        // Include entries appended while reading and keep live output available on I/O failure.
        synchronized(this) {
            if (sequence.value > index.sequence) {
                for (line in live) if (line.entry.optLong("sequence") > index.sequence)
                    index.add(line.entry, line.section)
            }
        }
        index.window(query, level, expanded)
    }.get()

    fun exportTo(output: OutputStream) {
        // Snapshot at most 10 MiB locally; a slow document provider never holds up the log writer.
        val snapshot = worker.submit<List<ByteArray>> { drain(); files().map { it.readBytes() } }.get()
        snapshot.forEach { bytes ->
            output.write(bytes)
            if (bytes.isNotEmpty() && bytes.last() != 10.toByte()) output.write(10)
        }
    }
}
