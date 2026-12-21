package moe.baas.aio

import android.content.Context
import org.json.JSONObject

internal val logLevels = listOf("LOG", "INFO", "WARNING", "ERROR", "CRITICAL")
internal fun logTerms(query: String) = query.split(Regex("""\s+""")).filter { it.isNotEmpty() }.distinct()

/** A compact, disposable index. Never retain the JSON objects or a copy of the journal. */
internal class LogHistory(context: Context?, private val liveSession: String) {
    class Row(val id: Int, val level: Int, val message: String)
    data class Group(
        val id: Int, val section: LogSection?, val hits: List<Row>, val rows: List<Row>,
        val expandable: Boolean, val open: Boolean,
    ) {
        val expanded = if (open) rows else null
        fun copyText() = rows.joinToString("\n") { "[${logLevels[it.level]}] ${it.message}" }
    }

    private class Run(var section: LogSection?) {
        val rows = ArrayList<Row>()
    }

    private var nextId = 0
    private val runs = ArrayList<Run>()
    private val legacy = LogSections(context)
    private var session: String? = null
    private var tagged = false
    private var awaitingInit = false
    private var schedule: Run? = null
    private var section: LogSection? = null
    var sequence = 0L
        private set

    fun read(entry: JSONObject) {
        val source = entry.optString("session")
        if (session != source) {
            session = source
            tagged = false
            awaitingInit = false
            schedule = null
            legacy.clear()
        }
        if (entry.has("section")) {
            tagged = true
            section = entry.optJSONObject("section")?.let(LogSection::read)
        }
        if (!tagged) {
            val time = entry.optLong("timeMs", (entry.optDouble("time", 0.0) * 1000).toLong())
            val text = entry.optString("message")
            val level = entry.optInt("level", 1)
            // Older manual runs start in the same process without a profile marker.
            if (level == 1 && text.startsWith("---") && text.contains("Initializing All Data")) {
                if (!awaitingInit) legacy.clear()
                awaitingInit = false
            }
            // The old multi-line scheduler preamble belongs to the first task actually started.
            if (level == 1 && text == "Scheduler : {") schedule = Run(null).also { runs.add(it) }
            val previous = legacy.current
            legacy.message(level, text, time)
            if (previous !== legacy.current) {
                awaitingInit = text.startsWith("Managed profile: ")
                schedule?.section = legacy.current
                schedule = null
            }
            section = if (schedule == null) legacy.current else null
        }
        add(entry, section)
    }

    fun add(entry: JSONObject, label: LogSection?) {
        val number = entry.optLong("sequence")
        if (entry.optString("session") == liveSession) sequence = maxOf(sequence, number)
        val run = runs.lastOrNull()?.takeIf { it.section == label } ?: Run(label).also { runs.add(it) }
        run.rows.add(Row(++nextId, entry.optInt("level", 1).coerceIn(0, 4), entry.optString("message")))
    }

    fun window(query: String, level: Int, expanded: Set<LogSection>): TaskLog.Window {
        val terms = logTerms(query)
        val result = ArrayList<Group>()
        var remaining = TaskLog.WINDOW
        for (run in runs.asReversed()) {
            val header = run.section
            val pending = if (header == null) terms else terms.filterNot { header.search.contains(it, ignoreCase = true) }
            val hits = ArrayList<Row>()
            for (row in run.rows.asReversed()) {
                if (level != 0 && level != row.level) continue
                if (!pending.all { term -> row.message.contains(term, ignoreCase = true) ||
                        logLevels[row.level].contains(term, ignoreCase = true) }) continue
                hits.add(row)
                if (--remaining == 0) break
            }
            if (hits.isEmpty()) continue
            val shown = hits.asReversed()
            val more = header != null && hits.size < run.rows.size
            val rows = if (more) run.rows.toList() else shown
            val expandable = more && (level != 0 || terms.isNotEmpty())
            result.add(Group(run.rows.first().id, header, shown, rows, expandable, expandable && header in expanded))
            if (remaining == 0) break
        }
        return TaskLog.Window(result.asReversed(), sequence, TaskLog.WINDOW - remaining)
    }
}
