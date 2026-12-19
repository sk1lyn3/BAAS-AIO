package moe.baas.aio

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.withLock

/** Owns profile files; BAAS remains the owner of task configuration and scheduling. */
class ProfileStore(private val context: Context) {
    companion object {
        private val configLock = Any()
        private val configInUse = androidx.compose.runtime.mutableStateOf<String?>(null)
        fun canEditConfig(id: String) = configInUse.value != id

        // Only claiming a profile and saving its parameters share this short lock.
        @JvmStatic fun beginConfigUse(path: String) = synchronized(configLock) {
            check(configInUse.value == null) { "A configuration is already in use" }
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                configInUse.value = File(path).name
            }
        }
        @JvmStatic fun endConfigUse() = synchronized(configLock) {
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { configInUse.value = null }
        }

        private val eventLock = java.util.concurrent.locks.ReentrantLock()
        @JvmStatic fun lockEvents() = eventLock.lock()
        @JvmStatic fun unlockEvents() = eventLock.unlock()

        fun validateEvents(events: JSONArray) {
            require(events.length() <= 256) { "Too many tasks" }
            val names = mutableSetOf<String>()
            for (i in 0 until events.length()) {
                val event = events.getJSONObject(i); val name = event.getString("func_name")
                require(name.matches(Regex("[a-zA-Z0-9_]+")) && names.add(name)) { "Invalid or duplicate task: $name" }
                require(event.get("enabled") is Boolean && event.getString("event_name").isNotBlank()) { "Invalid task: $name" }
                for (field in listOf("priority", "interval", "next_tick")) {
                    require(event.get(field) is Number && event.getDouble(field).isFinite()) { "Invalid $field in $name" }
                }
                require(event.getDouble("next_tick") >= 0) { "Invalid next_tick in $name" }
                for (field in listOf("daily_reset", "disabled_time_range", "pre_task", "post_task")) event.getJSONArray(field)
                for (field in listOf("pre_task", "post_task")) {
                    val tasks = event.getJSONArray(field)
                    for (n in 0 until tasks.length()) require(tasks.get(n) is String) { "Invalid $field in $name" }
                }
                val reset = event.getJSONArray("daily_reset")
                for (n in 0 until reset.length()) {
                    val at = reset.getJSONArray(n)
                    require(at.length() == 3 && at.getInt(0) in 0..23 && at.getInt(1) in 0..59 && at.getInt(2) in 0..59) { "Invalid daily reset in $name" }
                }
                val disabled = event.getJSONArray("disabled_time_range")
                for (n in 0 until disabled.length()) {
                    val range = disabled.getJSONArray(n); require(range.length() == 2) { "Invalid disabled time range" }
                    for (p in 0..1) {
                        val at = range.getJSONArray(p)
                        require(at.length() == 3 && at.getInt(0) in 0..23 && at.getInt(1) in 0..59 && at.getInt(2) in 0..59) { "Invalid disabled time range" }
                    }
                }
            }
        }
    }
    data class Profile(val id: String, val name: String, val server: String, val path: File) {
        val runnable get() = server in GameServer.androidPackages
        val gamePackage get() = GameServer.androidPackages[server] ?: error("Unsupported Android game: $server")
        override fun toString() = "$name · $server"
    }
    private val root = File(context.filesDir, "profiles")
    private val preferences = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    fun initialize(): List<Profile> {
        root.mkdirs()
        val existing = readProfiles(migrate = true)
        if (existing.isNotEmpty()) return existing
        val legacy = File(context.filesDir, "daily-JP_Phone")
        val template = JSONObject(CoreData.read(context, "profile-defaults.json"))
        val config = if (File(legacy, "config.json").exists()) JSONObject(File(legacy, "config.json").readText()) else template.getJSONObject("config")
        val events = if (File(legacy, "event.json").exists()) JSONArray(File(legacy, "event.json").readText()) else template.getJSONArray("events")
        val profile = create(if (legacy.exists()) "JP_Phone" else "default", config, events)
        template.optJSONArray("switch")?.let { write(File(profile.path, "switch.json"), it.toString(2)) }
        select(profile.id)
        return listOf(profile)
    }
    fun list(): List<Profile> = readProfiles(migrate = false)
    private fun readProfiles(migrate: Boolean) = root.listFiles().orEmpty()
        .mapNotNull { readProfile(it, migrate) }.sortedBy { it.name }
    private fun readProfile(dir: File, migrate: Boolean): Profile? {
        if (!dir.isDirectory || !File(dir, "profile.json").isFile) return null
        val metadata = JSONObject(File(dir, "profile.json").readText())
        val server = metadata.optString("server").ifBlank {
            JSONObject(File(dir, "config.json").readText()).optString("server", "日服")
        }
        // Only initialization migrates legacy metadata. Core can rewrite config.json in place.
        if (migrate && !metadata.has("server")) {
            write(File(dir, "profile.json"), metadata.put("server", server).toString(2))
        }
        return Profile(dir.name, metadata.getString("name"), server, dir)
    }
    fun get(id: String): Profile = root.listFiles()?.firstOrNull { it.name == id }
        ?.let { readProfile(it, migrate = false) } ?: error("Configuration not found")
    fun selected(): Profile = selected(initialize())
    internal fun selected(profiles: List<Profile>): Profile {
        val id = preferences.getString("selected", null)
        return profiles.firstOrNull { it.id == id } ?: profiles.first().also { select(it.id) }
    }
    fun select(id: String) { get(id); preferences.edit().putString("selected", id).apply() }
    fun events(profile: Profile): JSONArray =
        JSONArray(eventLock.withLock { File(profile.path, "event.json").readText() })

    // Edit the latest file under the same lock as Python. The caller can display the committed result.
    private fun editEvents(id: String, edit: (Profile, JSONArray) -> Unit): JSONArray = eventLock.withLock {
        val profile = get(id)
        val file = File(profile.path, "event.json")
        val events = JSONArray(file.readText())
        edit(profile, events)
        write(file, events.toString(2))
        events
    }
    private fun JSONArray.task(name: String): JSONObject {
        val index = (0 until length()).first { getJSONObject(it).getString("func_name") == name }
        return getJSONObject(index)
    }
    fun setEnabled(id: String, name: String, enabled: Boolean) = editEvents(id) { _, events ->
        events.task(name).put("enabled", enabled)
    }
    /** Only after a downloaded Core has passed its startup checks. */
    fun migrateShops() {
        val catalog = ConfigCatalog(context)
        for (profile in list()) synchronized(configLock) {
            if (!canEditConfig(profile.id)) return@synchronized
            try {
                val file = File(profile.path, "config.json")
                val config = JSONObject(file.readText())
                if (catalog.alignShops(config)) write(file, config.toString(2))
            } catch (e: Exception) {
                android.util.Log.w("ProfileStore", "Shop migration skipped for " + profile.id, e)
            }
        }
    }
    data class ConfigSnapshot(val raw: String, val values: JSONObject)
    fun config(id: String, catalog: ConfigCatalog = ConfigCatalog(context)): ConfigSnapshot {
        val raw = File(get(id).path, "config.json").readText()
        val values = JSONObject(catalog.defaults.toString())
        val overrides = JSONObject(raw)
        overrides.keys().forEach { key -> values.put(key, overrides.get(key)) }
        catalog.alignShops(values)
        return ConfigSnapshot(raw, values)
    }
    fun saveConfig(id: String, baseline: ConfigSnapshot, changes: JSONObject): Unit = synchronized(configLock) {
        check(canEditConfig(id)) { "当前配置正在运行，请稍后保存" }
        val profile = get(id); val file = File(profile.path, "config.json")
        val currentRaw = file.readText()
        val catalog = ConfigCatalog(context)
        val current = JSONObject(currentRaw)
        catalog.alignShops(current)
        changes.keys().forEach { key ->
            // Core also writes resource counts and task state into this file.
            val saved = current.opt(key) ?: catalog.defaults.get(key)
            check(saved.toString() == baseline.values.get(key).toString()) { "配置已变化，请重新打开后编辑" }
            catalog.validate(key, changes.get(key), saved); current.put(key, changes.get(key))
        }
        if (changes.length() > 0) {
            // ConfigForm already moved the draft when the user changed server.
            if (changes.has("server")) catalog.alignShops(current, alreadyAligned = true)
            write(file, current.toString(2))
            if (changes.has("server")) {
                try {
                    val metadata = File(profile.path, "profile.json")
                    write(metadata, JSONObject(metadata.readText()).put("server", current.getString("server")).toString(2))
                } catch (error: Exception) {
                    write(file, currentRaw)
                    throw error
                }
            }
        }
    }
    fun saveEvent(id: String, name: String, baseline: String, changes: JSONObject) = editEvents(id) { profile, events ->
        val event = events.task(name)
        val before = JSONObject(baseline)
        val allowed = setOf("priority", "interval", "next_tick", "daily_reset", "disabled_time_range", "pre_task", "post_task")
        changes.keys().forEach { key ->
            require(key in allowed)
            check(event.get(key).toString() == before.get(key).toString()) { "该调度项已变化，请重新打开后编辑" }
            event.put(key, changes.get(key))
        }
        val names = (0 until events.length()).map { events.getJSONObject(it).getString("func_name") }.toSet()
        for (field in listOf("pre_task", "post_task")) {
            val tasks = event.getJSONArray(field)
            for (i in 0 until tasks.length()) require(tasks.getString(i) in names && tasks.getString(i) != name) { "无效关联任务" }
        }
        validate(JSONObject().put("server", profile.server), events)
    }
    fun reorder(id: String, names: List<String>) = editEvents(id) { _, events ->
        val priorities = names.withIndex().associateTo(mutableMapOf()) { it.value to it.index + 1 }
        require(names.size == events.length()) { "任务列表已变化，请刷新后重试" }
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            val priority = requireNotNull(priorities.remove(event.getString("func_name"))) { "任务列表已变化，请刷新后重试" }
            event.put("priority", priority)
        }
    }
    fun toggleAllEnabled(id: String) = editEvents(id) { _, events ->
        val indices = 0 until events.length()
        val enable = indices.any { !events.getJSONObject(it).getBoolean("enabled") }
        for (i in indices) events.getJSONObject(i).put("enabled", enable)
    }
    fun resetSchedule(id: String, nextDay: Boolean = false) = editEvents(id) { _, events ->
        val now = System.currentTimeMillis() / 1000.0
        val tick = if (nextDay) java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 4); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis / 1000.0 else now
        for (i in 0 until events.length()) events.getJSONObject(i).put("next_tick", tick)
    }
    fun resetTaskSchedule(id: String, name: String) = editEvents(id) { _, events ->
        events.task(name).put("next_tick", System.currentTimeMillis() / 1000.0)
    }
    fun newProfile(name: String, server: String): Profile {
        checkIdle(); require(name.trim().isNotEmpty() && name.length <= 80) { "请输入 1–80 字的配置名称" }
        require(server in GameServer.androidPackages) { "请选择支持的区服" }
        val defaults = JSONObject(CoreData.read(context, "profile-defaults.json"))
        val config = defaults.getJSONObject("config").put("server", server)
        val events = defaults.getJSONArray("events")
        // Match BAAS's initial event defaults; later server changes keep the user's schedule.
        if (GameServer.mode(server) != "CN") for (i in 0 until events.length()) {
            val reset = events.getJSONObject(i).getJSONArray("daily_reset")
            for (j in 0 until reset.length()) {
                val at = reset.getJSONArray(j)
                at.put(0, (at.getInt(0) + 23) % 24)
            }
        }
        val profile = create(name.trim(), config, events)
        write(File(profile.path, "switch.json"), defaults.getJSONArray("switch").toString(2))
        return profile
    }
    fun importJson(id: String, input: InputStream) {
        checkIdle()
        val buffer = java.io.ByteArrayOutputStream(); val chunk = ByteArray(8192)
        while (true) {
            val size = input.read(chunk); if (size < 0) break
            buffer.write(chunk, 0, size); require(buffer.size() <= 2 * 1024 * 1024) { "Configuration file exceeds 2 MiB" }
        }
        val bytes = buffer.toByteArray()
        require(bytes.size <= 2 * 1024 * 1024) { "Configuration file exceeds 2 MiB" }
        val text = bytes.toString(Charsets.UTF_8).trim(); val profile = get(id)
        val parser = org.json.JSONTokener(text); val parsed = parser.nextValue()
        require(parser.nextClean() == '\u0000') { "JSON 文件末尾有多余内容" }
        eventLock.withLock {
            if (parsed is JSONArray) {
                val events = parsed; validate(JSONObject().put("server", profile.server), events)
                write(File(profile.path, "event.json"), events.toString(2))
            } else {
                require(parsed is JSONObject) { "请选择 config.json 或 event.json" }
                val config = parsed; validate(config, events(profile))
                require(config.getString("server") == profile.server) { "区服不同，请先在设备配置中选择相同区服后导入" }
                write(File(profile.path, "config.json"), config.toString(2))
            }
        }
    }
    fun duplicate(id: String): Profile {
        checkIdle()
        val old = get(id)
        val copy = create("${old.name} copy", JSONObject(File(old.path, "config.json").readText()), events(old))
        val layout = File(old.path, "switch.json")
        if (layout.exists()) write(File(copy.path, "switch.json"), layout.readText())
        return copy
    }
    fun rename(id: String, name: String) {
        checkIdle(); require(name.isNotBlank() && name.length <= 80) { "Name must be 1–80 characters" }
        require(list().none { it.id != id && it.name == name.trim() }) { "Configuration name already exists" }
        val profile = get(id)
        write(File(profile.path, "profile.json"), JSONObject().put("name", name.trim()).put("server", profile.server).toString(2))
    }
    fun delete(id: String) {
        checkIdle(); require(list().size > 1) { "Keep at least one configuration" }
        ManagedMode.attach(context)
        check(get(id).path.deleteRecursively()) { "Could not remove configuration" }
        ManagedMode.select(id, false)
        selected()
    }
    /** Reads only BAAS profile filenames; never extracts arbitrary archive paths. */
    fun importZip(input: InputStream): List<Profile> {
        checkIdle()
        val groups = linkedMapOf<String, MutableMap<String, String>>()
        var total = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val parts = entry.name.split('/')
                require(!entry.name.startsWith('/') && '\\' !in entry.name && parts.none { it == ".." }) { "Invalid archive path" }
                val name = parts.last()
                if (!entry.isDirectory && name in setOf("config.json", "event.json", "switch.json")) {
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val size = zip.read(chunk)
                        if (size < 0) break
                        buffer.write(chunk, 0, size)
                        require(buffer.size() <= 2 * 1024 * 1024) { "Configuration file exceeds 2 MiB" }
                    }
                    val body = buffer.toByteArray()
                    require(body.size <= 2 * 1024 * 1024) { "Configuration file exceeds 2 MiB" }
                    total += body.size; require(total <= 8 * 1024 * 1024) { "Configuration archive exceeds 8 MiB" }
                    val key = parts.dropLast(1).joinToString("/")
                    val group = groups.getOrPut(key) { linkedMapOf() }
                    require(group.put(name, body.toString(Charsets.UTF_8)) == null) { "Duplicate configuration file" }
                    require(groups.size <= 32) { "Import at most 32 configurations at a time" }
                }
                zip.closeEntry()
            }
        }
        require(groups.isNotEmpty()) { "ZIP must contain config.json and event.json" }
        val parsed = groups.map { (path, files) ->
            require(files.keys.containsAll(setOf("config.json", "event.json"))) { "Missing config.json or event.json in $path" }
            val config = JSONObject(files.getValue("config.json")); val events = JSONArray(files.getValue("event.json"))
            validate(config, events)
            val layout = files["switch.json"]?.let { JSONArray(it).toString(2) }
            Triple(path.substringAfterLast('/').ifBlank { "Imported" }.take(80), config, events) to layout
        }
        val imported = mutableListOf<Profile>()
        try { parsed.forEach { (profile, layout) ->
            val (name, config, events) = profile
            val created = create(name, config, events); imported += created
            if (layout != null) write(File(created.path, "switch.json"), layout)
        } }
        catch (error: Exception) { imported.forEach { it.path.deleteRecursively() }; throw error }
        return imported
    }
    fun exportZip(id: String, output: OutputStream) {
        checkIdle(); val profile = get(id)
        ZipOutputStream(output).use { zip ->
            for (name in listOf("config.json", "event.json", "switch.json").filter { File(profile.path, it).exists() }) {
                val folder = profile.name.replace('/', '_').replace('\\', '_').let {
                    if (it == "." || it == "..") "Configuration" else it
                }
                zip.putNextEntry(ZipEntry("$folder/$name"))
                zip.write(File(profile.path, name).readBytes()); zip.closeEntry()
            }
        }
    }
    private fun create(name: String, config: JSONObject, events: JSONArray): Profile {
        validate(config, events)
        val existing = list().map { it.name }.toSet()
        var label = name; var suffix = 2
        while (label in existing) { label = "$name ($suffix)"; suffix++ }
        val id = UUID.randomUUID().toString(); val dir = File(root, id)
        check(dir.mkdirs()) { "Could not create configuration" }
        try {
            write(File(dir, "config.json"), config.toString(2))
            write(File(dir, "event.json"), events.toString(2))
            write(File(dir, "profile.json"), JSONObject().put("name", label).put("server", config.getString("server")).toString(2))
        } catch (error: Exception) { dir.deleteRecursively(); throw error }
        return get(id)
    }
    private fun validate(config: JSONObject, events: JSONArray) {
        require(config.optString("server").isNotBlank()) { "config.json is missing server" }
        validateEvents(events)
    }
    private fun checkIdle() { check(!TaskRuntime.isActive) { "Stop the workflow before changing configurations" } }
    private fun write(file: File, text: String) {
        val atomic = AtomicFile(file); val stream = atomic.startWrite()
        try { stream.write(text.toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
        catch (error: Throwable) { atomic.failWrite(stream); throw error }
        if (file.name == "event.json") ManagedMode.scheduleChanged(context)
    }
}
