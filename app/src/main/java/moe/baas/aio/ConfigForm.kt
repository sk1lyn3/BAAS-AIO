package moe.baas.aio

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.baas.aio.UiTheme.item
import org.json.JSONArray
import org.json.JSONObject

/** Shared draft and native parameter controls for inline and standalone settings (Compose rendering). */
class ConfigForm(private val context: Context, val profileId: String, state: Bundle? = null,
                 val catalog: ConfigCatalog = ConfigCatalog(context),
                 private val changed: () -> Unit = {}) {
    private val store = ProfileStore(context)
    private var baseline = if (state == null) store.config(profileId, catalog) else
        ProfileStore.ConfigSnapshot(state.getString("baseline")!!, JSONObject(state.getString("original")!!))
    private var draft = JSONObject(state?.getString("draft") ?: baseline.values.toString())
    /** Incremented whenever the original implementation would re-render the field views. */
    private var renders by mutableIntStateOf(0)
    /** Incremented on every draft/text change so dirty/valid observers recompose. */
    var stamp by mutableIntStateOf(0)
        private set
    /** Texts of rendered number inputs (cleared on re-render, like recreated NumberInputs). */
    private val numberTexts = mutableStateMapOf<String, String>()
    private val numberRules = mutableMapOf<String, NumberRules>()
    private var menuFor by mutableStateOf<String?>(null)
    val canEdit get() = ProfileStore.canEditConfig(profileId)
    private var editable = canEdit
    private fun column() = UiTheme.column(context)
    private fun row() = UiTheme.row(context, Gravity.CENTER_VERTICAL)
    private fun text(value: String, size: Float = 13f) = UiTheme.text(context, value, size)
    val valid get() = numberTexts.all { (key, text) -> numberRules[key]?.valid(text) != false }
    // The draft is a JSONObject: count/dirty observers need the stamp as well as its value.
    val changeCount by androidx.compose.runtime.derivedStateOf {
        stamp
        changes().length()
    }
    val dirty get() = changeCount > 0 || !valid
    private fun redraw() {
        numberTexts.clear(); renders++; stamp++
        changed()
    }
    fun refreshEnabled() {
        if (editable != canEdit) { editable = canEdit; stamp++; changed() }
    }
    fun reloadIfClean() {
        if (!dirty) { baseline = store.config(profileId, catalog); draft = JSONObject(baseline.values.toString()); redraw() }
    }
    fun reset() { draft = JSONObject(baseline.values.toString()); redraw() }
    fun save() {
        check(valid) { context.getString(R.string.input_check_numbers) }
        store.saveConfig(profileId, baseline, changes())
        baseline = store.config(profileId, catalog); draft = JSONObject(baseline.values.toString()); redraw()
    }
    fun saveState() = Bundle().apply {
        putString("profileId", profileId); putString("baseline", baseline.raw)
        putString("original", baseline.values.toString()); putString("draft", draft.toString())
    }
    private fun changes() = JSONObject().apply {
        fun include(key: String) {
            if (draft.get(key).toString() != baseline.values.get(key).toString()) put(key, draft.get(key))
        }
        (catalog.fields() + catalog.otherFields).forEach { include(it.getString("key")) }
        // The lesson picker saves these alongside counts, without standalone settings.
        if (catalog.defaults.has(LessonPlan.ORDER)) include(LessonPlan.ORDER)
        if (draft.has(LessonPlan.REWARDS)) include(LessonPlan.REWARDS)
    }
    private fun set(field: JSONObject, value: Any, refresh: Boolean = true) =
        set(mapOf(field.getString("key") to value), refresh)

    private fun set(values: Map<String, Any>, refresh: Boolean = true) {
        check(canEdit) { context.getString(R.string.config_running_read_only) }
        values.forEach { (key, value) -> catalog.validate(key, value, baseline.values.get(key)) }
        values.forEach { (key, value) -> draft.put(key, value) }
        if ("server" in values) catalog.alignShops(draft)
        if (refresh) redraw() else { stamp++; changed() }
    }
    private fun shown(key: String): Boolean {
        if ((key.contains("invite2_") || key == "favorStudent2") && !draft.getBoolean("cafe_reward_has_no2_cafe")) return false
        for (n in 1..2) {
            if (key == "cafe_reward_invite${n}_starred_student_position") return draft.getString("cafe_reward_invite${n}_criterion") == "starred"
            if (key == "favorStudent$n") return draft.getString("cafe_reward_invite${n}_criterion") == "name"
        }
        if (key == "side_team_attribute") return draft.getString("choose_team_method") == "side"
        if (key == "preset_team_attribute") return draft.getString("choose_team_method") == "preset"
        for (n in 2..3) if (key.contains("phase$n") || key.contains("phase_${n}_")) return draft.getInt("create_phase") >= n
        return true
    }
    private fun display(field: JSONObject, value: Any): String {
        if (field.optBoolean("readOnly")) return when (value) { is JSONArray -> context.getString(R.string.item_count, value.length()); is JSONObject -> context.getString(R.string.item_count, value.length()); else -> value.toString() }
        if (field.getString("key") == LessonPlan.TIMES && value is JSONArray) {
            val counts = (0 until value.length()).map { value.optInt(it) }
            return context.getString(R.string.lesson_summary, counts.count { it > 0 }, counts.sum())
        }
        if (value is JSONArray) return when (field.optString("kind")) {
            "shop" -> context.getString(R.string.goods_count, (0 until value.length()).count { value.optInt(it) == 1 })
            "teams" -> context.getString(R.string.team_count, value.length())
            else -> if (field.getString("key") == "lesson_favorStudent" && value.length() > 0)
                context.getString(R.string.student_count, value.length())
            else (0 until value.length()).joinToString("、") { value.get(it).toString() }.ifEmpty { context.getString(R.string.input_not_set) }
        }
        if (field.getString("key") == "main_story_regions") return value.toString().ifEmpty { context.getString(R.string.story_all_chapters) }
        val choices = field.optJSONArray("options")
        if (choices != null) for (i in 0 until choices.length()) {
            val choice = choices.getJSONObject(i)
            if (choice.getString("value") == value.toString()) return choice.getString("label")
        }
        return value.toString().ifEmpty { context.getString(R.string.input_not_set) }
    }
    /** One catalog group's fields (former render(group, fields)). [extras] follow their field like before. */
    @Composable
    fun Fields(group: Int, extras: Map<String, @Composable () -> Unit> = emptyMap()) {
        val groupFields = catalog.groups.getJSONObject(group).getJSONArray("fields")
        Fields((0 until groupFields.length()).map { groupFields.getJSONObject(it) }, extras)
    }

    /** Returns visible fields in [group] matching [query] (or all fields if group title matches). */
    fun matchingFields(group: Int, query: String): List<JSONObject> {
        val obj = catalog.groups.getJSONObject(group)
        val groupFields = obj.getJSONArray("fields")
        val all = (0 until groupFields.length()).map { groupFields.getJSONObject(it) }
        val q = query.trim()
        if (q.isEmpty() || obj.getString("title").contains(q, ignoreCase = true)) return all
        return all.filter { field ->
            val key = field.getString("key")
            shown(key) && (field.getString("label").contains(q, ignoreCase = true) || key.contains(q, ignoreCase = true))
        }
    }

    fun matchingOtherFields(query: String): List<JSONObject> {
        val q = query.trim()
        if (q.isEmpty() || ConfigCatalog.OTHER.contains(q, ignoreCase = true)) return catalog.otherFields
        return catalog.otherFields.filter { field ->
            val key = field.getString("key")
            field.getString("label").contains(q, ignoreCase = true) || key.contains(q, ignoreCase = true)
        }
    }

    /** 其他参数: core settings outside the catalog groups. */
    @Composable
    fun OtherFields() = Fields(catalog.otherFields, emptyMap())

    @Composable
    fun Fields(fields: List<JSONObject>, extras: Map<String, @Composable () -> Unit>) {
        renders // re-render trigger
        stamp
        key(renders) {
            Column {
                var first = true
                val active = !canEdit
                val drill = fields.filter {
                    val key = it.getString("key")
                    key == "drill_difficulty_list" || key == "drill_fight_formation_list"
                }
                for (field in fields) {
                    val key = field.getString("key")
                    if (!shown(key)) continue
                    if (field in drill && field != drill.first()) continue
                    if (!first && field.optBoolean("divider", true)) Box(Modifier.fillMaxWidth().height(1.dp).background(Ui.Divider))
                    first = false
                    if (field in drill) DrillRounds(drill, !active) else Line(field, key, draft.get(key), active)
                    extras[key]?.let { Box(Modifier.item()) { it() } }
                }
            }
        }
    }

    @Composable
    private fun Line(field: JSONObject, key: String, value: Any, active: Boolean) {
        // Begin decoding only when an editable picker field is actually shown.
        if (!active && (key == "lesson_favorStudent" || key == "hardPriority") && LocalTabSelected.current) {
            androidx.compose.runtime.LaunchedEffect(key) {
                if (StudentCatalog.loaded() == null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    // The dialog owns error reporting and the manual fallback.
                    runCatching { StudentCatalog.load(context.applicationContext) }
                }
            }
        }
        val label = field.getString("label")
        val fieldAlpha = if (active) .55f else 1f
        val locked = field.optBoolean("readOnly")
        val boolean = !locked && value is Boolean
        val number = !locked && !boolean && ((value is Number && catalog.defaults.get(key) is Number) || field.optBoolean("numeric")) && field.optJSONArray("options")?.length() == 0
        Ui.Quiet {
            Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
                .then(when {
                    boolean -> Modifier.clickable(enabled = !active) { safely { set(field, !(value as Boolean), refresh = key == "cafe_reward_has_no2_cafe") } }
                    number || locked -> Modifier
                    else -> Modifier.clickable(enabled = !active) { safely { edit(field) } }
                })
                .padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BText(label, 12.5f, modifier = Modifier.weight(1f, fill = false).alpha(fieldAlpha), padding = PaddingValues(0.dp), maxLines = 2)
                    HelpTip(key, label = label)
                }
                when {
                    boolean -> CompactSwitch(value as Boolean, label, Modifier.size(42.dp, 36.dp).alpha(fieldAlpha), enabled = !active) { checked ->
                        safely { set(field, checked, refresh = key == "cafe_reward_has_no2_cafe") }
                    }
                    number -> {
                        val original = catalog.defaults.get(key)
                        val integer = when (original) { is Int, is Long -> true; is Number -> false; else -> key != "screenshot_interval" }
                        val min = if (field.isNull("min")) null else field.get("min").toString().toBigDecimal()
                        val max = if (field.isNull("max")) {
                            if (original is Int) Int.MAX_VALUE.toBigDecimal() else if (original is Long) Long.MAX_VALUE.toBigDecimal() else null
                        } else field.get("max").toString().toBigDecimal()
                        val rules = NumberRules(min, max, (if (integer) "1" else "0.1").toBigDecimal(), integer, original == "")
                        numberRules[key] = rules
                        NumberField(numberTexts[key] ?: value.toString(), { text ->
                            numberTexts[key] = text; stamp++
                            val raw = rules.value(text)
                            if (raw == null) changed() else safely {
                                val parsed: Any = when (original) {
                                    is Int -> raw.toBigDecimal().intValueExact()
                                    is Long -> raw.toBigDecimal().longValueExact()
                                    is Number -> raw.toDouble()
                                    else -> raw
                                }
                                set(field, parsed, refresh = false)
                            }
                        }, label, rules, Modifier.width(132.dp).alpha(fieldAlpha), editable = !active)
                    }
                    else -> Box(Modifier.alpha(fieldAlpha)) {
                        Row(Modifier.size(132.dp, 36.dp).field(), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Text(display(field, value),
                                Modifier.weight(1f).padding(start = 8.dp, top = 2.dp, bottom = 2.dp),
                                style = textStyle(13f, Ui.Navy).copy(textAlign = TextAlign.End, platformStyle = PlatformTextStyle(includeFontPadding = false)),
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (locked) Box(Modifier.width(10.dp)) else Chevron(menuFor == key, Modifier.width(20.dp).fillMaxHeight(), alpha = .65f)
                        }
                        if (key == LessonPlan.TIMES && menuFor == key) {
                            val plan = androidx.compose.runtime.remember { LessonPlan(catalog, draft) }
                            LessonPicker(plan, dismiss = { menuFor = null }, manual = {
                                editText(field, plan.times()) { replacement ->
                                    val counts = replacement as JSONArray
                                    require(counts.length() <= plan.names.size) {
                                        context.getString(R.string.lesson_region_limit, plan.names.size)
                                    }
                                    catalog.validate(key, counts)
                                    plan.counts.indices.forEach { plan.setCount(it, counts.optInt(it, 0).toString()) }
                                }
                            }, confirm = {
                                safely { set(plan.changes()); menuFor = null }
                            })
                        } else if (menuFor == key) {
                            val options = field.getJSONArray("options")
                            val labels = (0 until options.length()).map { options.getJSONObject(it).getString("label") }
                            val selected = (0 until options.length()).firstOrNull { options.getJSONObject(it).getString("value") == value.toString() } ?: -1
                            ChoicePopup(labels, selected, 132.dp, onDismiss = { menuFor = null }) { index ->
                                safely {
                                    val choice = options.getJSONObject(index).getString("value")
                                    set(field, if (catalog.defaults.get(key) is Number) choice.toInt() else choice)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    private fun edit(field: JSONObject) {
        val key = field.getString("key"); val value = draft.get(key)
        if (key == "hardPriority") {
            StudentPicker.showHard(context, context.getString(R.string.hard_stage_picker), value.toString(),
                onManual = { editText(field, it) }, onDone = { safely { set(field, it) } })
            return
        }
        if (key == "lesson_favorStudent") {
            StudentPicker.show(context, field.getString("label"), value as JSONArray,
                onManual = { editText(field, value) }, onDone = { safely { set(field, it) } })
            return
        }
        when (field.optString("kind")) {
            "shop" -> editShop(field, value as JSONArray)
            "teams" -> editTeams(field, value as JSONArray)
            "slots" -> menuFor = key
            else -> {
                val options = field.optJSONArray("options")
                if (options != null && options.length() > 0) menuFor = key
                else editText(field, value)
            }
        }
    }
    private fun editText(field: JSONObject, value: Any, accept: (Any) -> Unit = { set(field, it) }) {
        val input = UiTheme.input(context).apply {
            setText(if (value is JSONArray) (0 until value.length()).joinToString(", ") { value.getString(it) } else value.toString())
            if (field.optBoolean("numeric") || catalog.defaults.get(field.getString("key")) is Number) {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setSingleLine(true)
            }
            else { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; maxLines = 4 }
        }
        input.contentDescription = field.getString("label")
        val panel = UiTheme.inputPanel(context, input)
        val dialog = UiTheme.dialog(context).setTitle(field.getString("label")).setView(panel)
            .setNegativeButton(context.getString(R.string.action_cancel), null).setPositiveButton(context.getString(R.string.action_ok), null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                safely {
                    val raw = input.text.toString().trim()
                    val replacement: Any = if (ConfigCatalog.isListText(field.getString("key"))) ConfigCatalog.splitList(raw)
                    else when (catalog.defaults.get(field.getString("key"))) {
                        is Int, is Long -> raw.toInt()
                        is Number -> raw.toDouble()
                        is JSONArray -> if (field.optString("kind") == "slots") {
                            // Region positions matter: reject missing entries instead of shifting later regions.
                            val items = if (raw.isEmpty()) emptyList() else raw.split(Regex("[,，]\\s*|\\r?\\n"))
                            JSONArray(items.map { requireNotNull(it.trim().toIntOrNull()) { context.getString(R.string.input_comma_integers) } })
                        } else JSONArray(raw.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() })
                        else -> if (field.getString("key") == "main_story_regions") MainStoryEpisodes.normalize(raw) else raw
                    }
                    accept(replacement); dialog.dismiss()
                }
            }
        }; dialog.show()
    }
    private fun editShop(field: JSONObject, value: JSONArray) {
        val mode = GameServer.mode(draft.getString("server"))
        val goods = catalog.static.getJSONObject(field.getString("goods")).getJSONArray(mode)
        val fallback = if (field.getString("key").startsWith("Tactical")) context.getString(R.string.currency_tactical) else context.getString(R.string.currency_credits)
        ShopPicker.show(context, field.getString("label"), goods, value, fallback) { safely { set(field, it) } }
    }

    /** side/preset_team_attribute: list of groups, each a list of attribute values; tap a slot to choose. */
    private fun editTeams(field: JSONObject, value: JSONArray) {
        val copy = JSONArray(value.toString()); val body = column()
        val choices = field.getJSONArray("options")
        val values = (0 until choices.length()).map { choices.getJSONObject(it).getString("value") }
        val labels = (0 until choices.length()).map { choices.getJSONObject(it).getString("label") }
        fun label(v: String) = labels.getOrNull(values.indexOf(v)) ?: v
        fun paint(chip: android.widget.TextView, v: String) {
            chip.text = label(v)
            chip.contentDescription = "${chip.tag}：${label(v)}"
            val unused = v == "Unused"
            chip.setTextColor(if (unused) UiTheme.muted else UiTheme.blue)
            chip.background = UiTheme.background(context, if (unused) UiTheme.pale else androidx.core.graphics.ColorUtils.setAlphaComponent(UiTheme.blue, 0x22), 10).apply {
                setStroke(UiTheme.dp(context, 1), if (unused) androidx.core.graphics.ColorUtils.setAlphaComponent(UiTheme.muted, 0x40) else UiTheme.blue)
            }
        }
        val preset = field.getString("key") == "preset_team_attribute"
        for (r in 0 until copy.length()) {
            val group = copy.getJSONArray(r)
            body.item(text(if (preset) context.getString(R.string.team_group, r + 1) else context.getString(R.string.team_number, r + 1), 12f))
            val controls = row()
            for (c in 0 until group.length()) {
                val chip = UiTheme.text(context, "", 13f).apply {
                    gravity = Gravity.CENTER; minHeight = UiTheme.dp(context, 40)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    tag = context.getString(R.string.team_slot, r + 1, c + 1)
                }
                paint(chip, group.getString(c))
                chip.setOnClickListener {
                    TilePicker.dropdown(chip, labels.map { TileItem(it) }, values.indexOf(group.getString(c))) { i ->
                        group.put(c, values[i]); paint(chip, values[i])
                    }
                }
                controls.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { if (c > 0) leftMargin = UiTheme.dp(context, 4) })
            }
            body.item(controls)
        }
        val panel = column().apply {
            setPadding(UiTheme.dp(context, 12), UiTheme.dp(context, 4), UiTheme.dp(context, 12), UiTheme.dp(context, 4))
            addView(ScrollView(context).apply { addView(body) }, LinearLayout.LayoutParams(-1, -2))
        }
        val dialog = UiTheme.dialog(context).setTitle(field.getString("label"))
            .setView(panel).setNegativeButton(context.getString(R.string.action_cancel), null).setPositiveButton(context.getString(R.string.action_ok), null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { safely { set(field, copy); dialog.dismiss() } } }
        dialog.show()
    }

    @Composable
    private fun DrillRounds(fields: List<JSONObject>, enabled: Boolean) {
        val choices = listOf("1", "2", "3", "4")
        repeat(3) { round ->
            if (round > 0) Divider(Ui.Divider)
            val title = context.getString(R.string.match_number, round + 1)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).alpha(if (enabled) 1f else .55f),
                verticalAlignment = Alignment.CenterVertically) {
                BText(title, 12.5f, modifier = Modifier.defaultMinSize(minWidth = 58.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (field in fields) {
                        val name = field.getString("label")
                        val values = draft.getJSONArray(field.getString("key"))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BText(name, 12f, Ui.Muted, Modifier.defaultMinSize(minWidth = 42.dp))
                            Segments(choices, values.getInt(round) - 1, Modifier.weight(1f),
                                enabled = enabled, descriptions = choices.map { "$title $name $it" }) { index ->
                                safely { set(field, JSONArray(values.toString()).put(round, index + 1), refresh = false) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun safely(action: () -> Unit) {
        try { action() } catch (error: Exception) { UiTheme.dialog(context).setMessage(error.message ?: context.getString(R.string.config_operation_failed)).setPositiveButton(context.getString(R.string.action_ok), null).show() }
    }
}
