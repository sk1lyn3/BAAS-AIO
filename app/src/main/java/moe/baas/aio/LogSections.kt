package moe.baas.aio

import android.content.Context
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The labels at execution time, independent of the profile currently selected in Home. */
internal data class LogSection(
    val profile: String, val server: String, val task: String, val title: String, val timeMs: Long,
) {
    val clock = if (timeMs <= 0) "" else {
        val time = Instant.ofEpochMilli(timeMs).atZone(ZoneId.systemDefault())
        time.format(if (time.toLocalDate() == java.time.LocalDate.now()) timeFormat else dateFormat)
    }
    private val mode = if (server.isEmpty()) "" else GameServer.mode(server)
    val search = listOf(profile, server, mode, if (mode == "CN") "国服" else "", task, title, clock, when (task) {
        "lesson" -> "课程表"
        "common_shop" -> "普通商店"
        else -> ""
    }).joinToString(" ")

    fun json(): JSONObject = JSONObject().put("profile", profile).put("server", server)
        .put("task", task).put("title", title).put("timeMs", timeMs)

    companion object {
        private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")
        private val dateFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
        fun read(value: JSONObject) = LogSection(value.optString("profile"), value.optString("server"),
            value.optString("task"), value.optString("title"), value.optLong("timeMs"))
    }
}

/** One per worker run or legacy journal reader. Only explicit execution boundaries change the label. */
internal class LogSections(private val context: Context?) {
    private val profiles = mutableMapOf<String, TaskProfile>()
    private val defaults by lazy {
        runCatching {
            ManualTasks.labels(JSONObject(CoreData.read(requireNotNull(context), "profile-defaults.json")).getJSONArray("events"))
        }.getOrDefault(emptyMap())
    }
    private var owner: TaskProfile? = null
    private var scheduled = false
    @Volatile var current: LogSection? = null
        private set

    fun profile(path: String, task: String, time: Long = System.currentTimeMillis()) {
        val id = path.substringAfterLast('/')
        val next = profiles.getOrPut(id) { TaskProfile.load(context, id) }
        if (owner === next && current?.task == task) return
        owner = next
        start(task, time)
    }

    fun task(task: String) {
        if (task != current?.task) start(task, System.currentTimeMillis())
    }

    private fun start(task: String, time: Long) {
        val profile = owner
        current = LogSection(profile?.name.orEmpty(), profile?.server.orEmpty(), task,
            ManualTasks.displayName(task, profile?.labels ?: defaults), time)
    }

    fun clear() {
        owner = null
        scheduled = false
        current = null
    }

    fun message(level: Int, text: String, time: Long) {
        if (level == 0 && (text.startsWith("Managed batch ") || text.startsWith("Managed schedule: "))) {
            owner = null
            if (current?.task != "" || text.startsWith("Managed batch profiles:"))
                current = LogSection("", "", "", context?.getString(R.string.failure_phase_managed).orEmpty(), time)
        }
        if (level != 1) return
        when {
            text.startsWith("Managed profile: ") -> {
                clear()
                profile(text.substringAfter(": "), "restart", time)
            }
            text.startsWith("Scheduler: ") -> {
                val first = if ("pre_task=[" in text) text.substringAfter("pre_task=['").substringBefore("'")
                    else text.substringAfter(": ").substringBefore(' ')
                start(first, time)
                scheduled = true
            }
            text.startsWith("current_task:") || text.startsWith("pre_task:") || text.startsWith("post_task:") -> {
                val task = taskStart.matchEntire(text)?.groupValues?.get(1) ?: return
                // The short scheduler banner and the first start line describe one run.
                if (!scheduled || task != current?.task) start(task, time)
                scheduled = false
            }
        }
    }

    companion object {
        private val taskStart = Regex("""(?:current|pre|post)_task: \[ (\w+) ] start""")
    }
}
