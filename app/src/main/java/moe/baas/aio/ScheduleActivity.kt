package moe.baas.aio

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class ScheduleActivity : PaneActivity() {
    override fun createPage(intent: Intent, close: () -> Unit) = SchedulePage(this, intent, close)
}

class SchedulePage(activity: Activity, intent: Intent, close: () -> Unit) : PanePage(activity, intent, close) {
    private val store by lazy { ProfileStore(this) }
    private lateinit var profileId: String
    private lateinit var name: String
    private val settings by lazy { ConfigCatalog(this).section(name) }
    private lateinit var original: String
    private lateinit var draft: JSONObject
    private lateinit var profileName: String
    private var parameters: ConfigForm? = null
    private var selectedTab by mutableIntStateOf(0)
    private val changed: (String) -> Unit = { runOnUiThread { parameters?.refreshEnabled() } }
    private val beijing = TimeZone.getTimeZone("GMT+08:00")
    private val decimal = NumberRules(integer = false)
    /** Former NumberInput views: recreated (reset to the draft) on every render(). */
    private var priority by mutableStateOf("")
    private var interval by mutableStateOf("")
    private var version by mutableIntStateOf(0)
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        try {
            profileId = state?.getString("profileId") ?: requireNotNull(intent.getStringExtra("profileId"))
            name = state?.getString("name") ?: requireNotNull(intent.getStringExtra("task"))
            val events = store.events(store.get(profileId))
            original = state?.getString("original") ?: (0 until events.length()).map { events.getJSONObject(it) }.first { it.getString("func_name") == name }.toString()
            draft = JSONObject(state?.getString("draft") ?: original)
            profileName = store.get(profileId).name
            if (settings != null) parameters = ConfigForm(this, profileId, state?.getBundle("parameters"))
            selectedTab = if (parameters == null) 1 else state?.getInt("selectedTab", 0) ?: 0
        } catch (error: Exception) {
            UiTheme.dialog(this).setMessage(error.message).setPositiveButton(getString(R.string.action_back)) { _, _ -> finish() }.show(); return
        }
        show(); render()
        TaskRuntime.observe(changed)
    }
    private fun capture() {
        val p = requireNotNull(decimal.value(priority)) { getString(R.string.schedule_invalid_priority) }.toDouble(); val i = requireNotNull(decimal.value(interval)) { getString(R.string.schedule_invalid_interval) }.toDouble()
        require(p.isFinite() && i.isFinite()) { getString(R.string.input_invalid_number) }
        if (p != draft.getDouble("priority")) draft.put("priority", p)
        if (i != draft.getDouble("interval")) draft.put("interval", i)
    }
    private fun changes() = JSONObject().apply {
        val before = JSONObject(original)
        for (key in listOf("priority", "interval", "next_tick", "daily_reset", "disabled_time_range", "pre_task", "post_task")) {
            val value = draft.get(key)
            val previous = before.get(key)
            // JSON serializes whole-valued doubles as integers; compare their numeric value.
            val equal = if (value is Number && previous is Number) value.toDouble() == previous.toDouble()
                else value.toString() == previous.toString()
            if (!equal) put(key, value)
        }
    }
    private fun render() {
        priority = draft.get("priority").toString(); interval = draft.get("interval").toString(); version++
    }

    @Composable
    override fun Content() {
        version
        Column(Modifier.fillMaxSize()) {
            PageHeader(draft.getString("event_name"), ::leave, Modifier.item(), subtitle = profileName)
            val form = parameters
            form?.stamp
            if (form != null) Segments(listOf(getString(R.string.schedule_parameters), getString(R.string.schedule_time)),
                selectedTab, Modifier.fillMaxWidth().item()) { selectedTab = it }
            val parameterScroll = rememberScrollState()
            val timeScroll = rememberScrollState()
            val editingParameters = form != null && selectedTab == 0
            val scroll = if (editingParameters) parameterScroll else timeScroll
            Column(Modifier.weight(1f).fillMaxWidth().fadingScrollbar(scroll).verticalScroll(scroll)) {
                if (editingParameters && form != null) {
                    val group = requireNotNull(settings)
                    val title = if (group == form.catalog.otherSection) ConfigCatalog.OTHER else form.catalog.groups.getJSONObject(group).getString("title")
                    BText(title, 12f, Ui.Muted, Modifier.fillMaxWidth().item())
                    BCard(Modifier.fillMaxWidth().item()) {
                        if (group == form.catalog.otherSection) form.OtherFields() else form.Fields(group)
                    }
                } else Fields()
            }
            Divider()
            Row(Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                BButton(getString(R.string.action_cancel), Modifier.weight(1f), minHeight = 42.dp) { leave() }
                BButton(getString(R.string.action_save), Modifier.weight(1f), primary = true, minHeight = 42.dp,
                    enabled = !editingParameters || (form != null && form.canEdit && form.valid && form.dirty)) { safely { save() } }
            }
        }
    }

    @Composable
    private fun Fields() {
        // JSON draft mutations need this read here so edited times and deleted rows echo immediately.
        version
        BText(getString(R.string.schedule_section_basic), 12f, Ui.Muted, Modifier.fillMaxWidth().item())
        BCard(Modifier.item(), padding = PaddingValues(14.dp, 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BText(getString(R.string.schedule_priority), 13f, weight = FontWeight.Medium, modifier = Modifier.weight(1f), padding = NoPadding)
                NumberField(priority, { priority = it }, getString(R.string.schedule_priority), decimal, Modifier.width(136.dp))
            }
            Spacer(Modifier.height(10.dp))
            Divider()
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BText(getString(R.string.schedule_interval_seconds), 13f, weight = FontWeight.Medium, modifier = Modifier.weight(1f), padding = NoPadding)
                NumberField(interval, { interval = it }, getString(R.string.schedule_interval), decimal, Modifier.width(136.dp))
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val presets = listOf(
                    getString(R.string.schedule_half_hour) to "1800",
                    getString(R.string.schedule_hourly) to "3600",
                    getString(R.string.schedule_daily) to "86400",
                    getString(R.string.schedule_once) to "-1",
                )
                presets.forEach { (label, secs) ->
                    val active = interval.toDoubleOrNull() == secs.toDouble()
                    BButton(
                        label,
                        Modifier.weight(1f),
                        flat = true,
                        minHeight = 32.dp,
                        minWidth = 0.dp,
                        textSize = 10.5f,
                        fill = if (active) Ui.Pale else Ui.BgBottom,
                        textColor = if (active) Ui.Blue else Ui.Muted,
                        padding = PaddingValues(horizontal = 4.dp),
                    ) { interval = secs }
                }
            }
        }

        BText(getString(R.string.schedule_next_beijing), 12f, Ui.Muted, Modifier.fillMaxWidth().item())
        BCard(Modifier.item(), padding = PaddingValues(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val tick = draft.getDouble("next_tick")
                BButton(
                    if (tick <= 0) getString(R.string.schedule_immediate)
                    else SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).apply { timeZone = beijing }.format(Date((tick * 1000).toLong())),
                    Modifier.weight(2f),
                    flat = true,
                    minHeight = 38.dp,
                    fill = Ui.BgBottom,
                ) { safely { capture(); chooseDate() } }
                BButton(
                    getString(R.string.schedule_immediate),
                    Modifier.weight(1f),
                    flat = true,
                    minHeight = 38.dp,
                    fill = Ui.Pale,
                    textColor = Ui.Blue,
                    bold = true,
                ) { safely { capture(); draft.put("next_tick", System.currentTimeMillis() / 1000.0); render() } }
            }
        }

        BText(getString(R.string.schedule_reset_beijing), 12f, Ui.Muted, Modifier.fillMaxWidth().item())
        BCard(Modifier.item(), padding = PaddingValues(12.dp)) {
            val reset = draft.getJSONArray("daily_reset")
            for (i in 0 until reset.length()) {
                val at = shiftHour(reset.getJSONArray(i), 8)
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BButton(clock(at), Modifier.weight(2f), flat = true, minHeight = 36.dp, fill = Ui.BgBottom) {
                        safely { capture(); chooseClock(at) { time -> reset.put(i, shiftHour(time, -8)); render() } }
                    }
                    BButton(
                        getString(R.string.action_delete),
                        Modifier.weight(1f),
                        flat = true,
                        minHeight = 36.dp,
                        fill = Ui.Danger.copy(alpha = .10f),
                        textColor = Ui.Danger,
                    ) { safely { capture(); reset.remove(i); render() } }
                }
            }
            BButton(
                getString(R.string.schedule_add_reset),
                Modifier.fillMaxWidth(),
                flat = true,
                minHeight = 36.dp,
                fill = Ui.Pale,
                textColor = Ui.Blue,
                icon = rememberVectorPainter(UiIcons.Add),
            ) { safely { capture(); chooseClock(JSONArray().put(4).put(0).put(0)) { at -> reset.put(shiftHour(at, -8)); render() } } }
        }

        BText(getString(R.string.schedule_disabled_local), 12f, Ui.Muted, Modifier.fillMaxWidth().item())
        BCard(Modifier.item(), padding = PaddingValues(12.dp)) {
            val disabled = draft.getJSONArray("disabled_time_range")
            for (i in 0 until disabled.length()) {
                val range = disabled.getJSONArray(i)
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BButton("${clock(range.getJSONArray(0))} — ${clock(range.getJSONArray(1))}", Modifier.weight(2f), flat = true, minHeight = 36.dp, fill = Ui.BgBottom) {
                        safely {
                            capture()
                            chooseClock(range.getJSONArray(0)) { start ->
                                chooseClock(range.getJSONArray(1)) { end -> disabled.put(i, JSONArray().put(start).put(end)); render() }
                            }
                        }
                    }
                    BButton(
                        getString(R.string.action_delete),
                        Modifier.weight(1f),
                        flat = true,
                        minHeight = 36.dp,
                        fill = Ui.Danger.copy(alpha = .10f),
                        textColor = Ui.Danger,
                    ) { safely { capture(); disabled.remove(i); render() } }
                }
            }
            BButton(
                getString(R.string.schedule_add_disabled),
                Modifier.fillMaxWidth(),
                flat = true,
                minHeight = 36.dp,
                fill = Ui.Pale,
                textColor = Ui.Blue,
                icon = rememberVectorPainter(UiIcons.Add),
            ) {
                safely {
                    capture()
                    chooseClock(JSONArray().put(0).put(0).put(0)) { start ->
                        chooseClock(JSONArray().put(1).put(0).put(0)) { end -> disabled.put(JSONArray().put(start).put(end)); render() }
                    }
                }
            }
        }

        BText(getString(R.string.schedule_section_dependencies), 12f, Ui.Muted, Modifier.fillMaxWidth().item())
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, label) in listOf("pre_task" to getString(R.string.schedule_pre_tasks), "post_task" to getString(R.string.schedule_post_tasks))) {
                SettingsCard(
                    getString(R.string.label_item_count, label, draft.getJSONArray(key).length()),
                    Modifier.item(),
                ) { safely { capture(); chooseTasks(key, label) } }
            }
        }
    }

    private fun save() {
        // Each tab saves its own file; switching tabs keeps both drafts intact.
        if (parameters != null && selectedTab == 0) parameters!!.save()
        else {
            capture(); store.saveEvent(profileId, name, original, changes())
            original = draft.toString()
        }
        if (parameters == null) finish()
        else Toast.makeText(this, getString(R.string.status_saved), Toast.LENGTH_SHORT).show()
    }
    private fun clock(at: JSONArray) = "%02d:%02d:%02d".format(at.getInt(0), at.getInt(1), at.getInt(2))
    // event.json stores reset clocks in UTC; only the editor converts to Beijing time.
    private fun shiftHour(at: JSONArray, offset: Int) = JSONArray()
        .put((at.getInt(0) + offset + 24) % 24).put(at.getInt(1)).put(at.getInt(2))
    private fun chooseClock(at: JSONArray, choose: (JSONArray) -> Unit) {
        TimePickerDialog(this, { _, hour, minute -> choose(JSONArray().put(hour).put(minute).put(at.getInt(2))) }, at.getInt(0), at.getInt(1), true).also { UiTheme.styleDialog(it) }.show()
    }
    private fun chooseDate() {
        val calendar = Calendar.getInstance(beijing).apply { timeInMillis = maxOf(System.currentTimeMillis(), (draft.getDouble("next_tick") * 1000).toLong()) }
        DatePickerDialog(this, { _, year, month, day ->
            TimePickerDialog(this, { _, hour, minute ->
                calendar.set(year, month, day, hour, minute, 0); calendar.set(Calendar.MILLISECOND, 0)
                draft.put("next_tick", calendar.timeInMillis / 1000.0); render()
            }, calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), true).also { UiTheme.styleDialog(it) }.show()
        }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH)).also { UiTheme.styleDialog(it) }.show()
    }
    private fun chooseTasks(key: String, label: String) {
        val events = store.events(store.get(profileId))
        val tasks = (0 until events.length()).map { events.getJSONObject(it) }.filter { it.getString("func_name") != name }
        val previous = draft.getJSONArray(key)
        val selected = (0 until previous.length()).map { previous.getString(it) }.toMutableList()
        val checks = BooleanArray(tasks.size) { tasks[it].getString("func_name") in selected }
        UiTheme.dialog(this).setTitle(label).setMultiChoiceItems(tasks.map { it.getString("event_name") }.toTypedArray(), checks) { _, i, checked ->
            val task = tasks[i].getString("func_name"); if (checked) { if (task !in selected) selected += task } else selected.remove(task)
        }.setNegativeButton(getString(R.string.action_cancel), null).setPositiveButton(getString(R.string.action_ok)) { _, _ -> draft.put(key, JSONArray(selected)); render() }.show()
    }
    private fun leave() = safely {
        if (!::draft.isInitialized) { finish(); return@safely }
        val modified = try { capture(); changes().length() > 0 } catch (_: Exception) { true }
        if (!modified && parameters?.dirty != true) finish()
        else UiTheme.dialog(this).setMessage(getString(R.string.confirm_discard_changes)).setNegativeButton(getString(R.string.action_continue_editing), null).setPositiveButton(getString(R.string.action_discard)) { _, _ -> finish() }.show()
    }
    override fun onBackPressed() = leave()
    override fun onResume() {
        super.onResume()
        parameters?.let { it.reloadIfClean(); it.refreshEnabled() }
    }
    override fun onDestroy() { TaskRuntime.remove(changed); super.onDestroy() }
    override fun onSaveInstanceState(state: Bundle) {
        if (::draft.isInitialized) {
            try { capture() } catch (_: Exception) {}
            state.putString("profileId", profileId); state.putString("name", name); state.putString("original", original); state.putString("draft", draft.toString())
            parameters?.let { state.putBundle("parameters", it.saveState()) }
            state.putInt("selectedTab", selectedTab)
        }; super.onSaveInstanceState(state)
    }
    private fun safely(action: () -> Unit) {
        try { action() } catch (error: Exception) { UiTheme.dialog(this).setMessage(error.message ?: getString(R.string.schedule_failed)).setPositiveButton(getString(R.string.action_ok), null).show() }
    }
}
