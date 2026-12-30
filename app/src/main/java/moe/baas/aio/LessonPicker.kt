package moe.baas.aio

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/** A short count list skips later regions. Missing reward rows allow all tiers, unlike an explicit empty row. */
internal class LessonPlan(catalog: ConfigCatalog, draft: JSONObject) {
    companion object {
        const val TIMES = "lesson_times"
        const val ORDER = "lesson_region_order"
        const val REWARDS = "lesson_each_region_object_priority"
        const val AFFECTION = "lesson_relationship_first"
        val tiers = listOf("primary", "normal", "advanced", "superior")
        val rules = NumberRules(BigDecimal.ZERO, 99.toBigDecimal())
    }

    private val table = catalog.static.getJSONObject("lesson_region_name")
    private val server = GameServer.mode(draft.getString("server"))
    private val regions = table.getJSONArray(if (server == "Global") "Global_zh-tw" else server)
    // The region order is shared. Use the app's Chinese labels, even for a Japanese game client.
    val names = List(regions.length()) { table.getJSONArray("CN").optString(it, regions.getString(it)) }
    private val savedTimes = draft.getJSONArray(TIMES)
    private val savedRewards = draft.getJSONArray(REWARDS)
    val counts = names.indices.map { savedTimes.optInt(it, 0).toString() }.toMutableStateList()
    val affection = draft.getBoolean(AFFECTION)
    private val canOrder = catalog.defaults.has(ORDER)
    private val savedOrder = draft.optJSONArray(ORDER)?.takeIf { canOrder } ?: JSONArray()
    private val initialSelection = (List(savedOrder.length()) { savedOrder.getInt(it) - 1 } + names.indices)
        .distinct().filter { it in names.indices && counts[it] != "0" }
    var selected by mutableStateOf(initialSelection)
        private set

    // Clearing the number while typing keeps the card in place. Only zero removes it.
    fun setCount(i: Int, value: String) {
        counts[i] = value
        if (value.toIntOrNull() == 0) selected -= i
        else if (i !in selected) selected = if (canOrder) selected + i else (selected + i).sorted()
    }

    private fun initial(i: Int): Set<String> = savedRewards.optJSONArray(i)?.let { row ->
        (0 until row.length()).map { row.getString(it) }.toSet()
    } ?: tiers.toSet()
    val rewards = names.indices.map(::initial).toMutableStateList()

    fun times(): JSONArray {
        val end = maxOf(savedTimes.length().coerceAtMost(counts.size), counts.indexOfLast { it.toInt() != 0 } + 1)
        return JSONArray(counts.take(end).map { it.toInt() })
    }

    fun changes(): Map<String, Any> = buildMap {
        if (counts.indices.any { counts[it].toInt() != savedTimes.optInt(it, 0) }) put(TIMES, times())
        if (canOrder && selected != initialSelection) {
            val order = if (selected == selected.sorted()) JSONArray() else JSONArray(selected.map { it + 1 })
            if (order.toString() != savedOrder.toString()) put(ORDER, order)
        }
        val changed = rewards.indices.filter { rewards[it] != initial(it) }
        if (changed.isNotEmpty()) {
            val rows = JSONArray(savedRewards.toString())
            for (i in changed) {
                while (rows.length() < i) rows.put(JSONArray(tiers))
                rows.put(i, JSONArray(tiers.filter { it in rewards[i] }))
            }
            put(REWARDS, rows)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LessonPicker(plan: LessonPlan, dismiss: () -> Unit, manual: () -> Unit, confirm: () -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val config = LocalConfiguration.current
        val compact = config.screenHeightDp < 480
        val wide = config.screenWidthDp >= 700
        val shape = RoundedCornerShape(22.dp)
        val counts = plan.counts.mapNotNull { it.toIntOrNull() }
        val valid = counts.size == plan.counts.size && counts.all { it in 0..99 }
        val labels = stringArrayResource(R.array.lesson_tiers)
        val line = Ui.Navy.copy(alpha = .1f)
        val scroll = rememberScrollState()
        Column(Modifier.padding(horizontal = 12.dp).widthIn(max = if (wide) 820.dp else 484.dp).fillMaxWidth()
            .heightIn(max = (config.screenHeightDp * if (compact) .96f else .9f).dp)
            .clip(shape).background(if (Ui.night) Ui.BgTop else Ui.Card).border(1.dp, line, shape)) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = if (compact) 4.dp else 10.dp,
                bottom = if (compact) 4.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                BText(stringResource(R.string.lesson_plan), 17f, weight = FontWeight.Bold, padding = NoPadding)
                Spacer(Modifier.width(10.dp))
                BText(stringResource(R.string.lesson_summary, counts.count { it > 0 }, counts.sum()),
                    12f, Ui.DeepBlue, Modifier.background(Ui.BlueDeep.copy(alpha = if (Ui.night) .34f else .1f), CircleShape),
                    weight = FontWeight.SemiBold, padding = PaddingValues(horizontal = 11.dp, vertical = 4.dp))
                Spacer(Modifier.weight(1f))
                BButton(stringResource(R.string.action_clear), flat = true, fill = Color.Transparent, stroke = null,
                    textColor = Ui.Muted, minWidth = 44.dp, minHeight = 36.dp, padding = PaddingValues(6.dp),
                    enabled = !valid || counts.any { it > 0 }) {
                    plan.counts.indices.forEach { plan.setCount(it, "0") }
                }
                if (wide) LessonActions(valid, dismiss, manual, confirm, wide = true)
            }
            Divider(line)
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).animateContentSize(tween(180)).fadingScrollbar(scroll).verticalScroll(scroll)
                .padding(horizontal = 14.dp, vertical = if (compact) 8.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                for (i in plan.selected) key(i) { LessonRegion(plan, i, labels, wide) }
                val available = plan.names.indices.filterNot { it in plan.selected }
                if (available.isNotEmpty()) {
                    BText(stringResource(R.string.lesson_add), 13f, Ui.Navy, weight = FontWeight.SemiBold,
                        padding = PaddingValues(horizontal = 3.dp, vertical = 2.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (i in available) key(i) {
                            BButton(plan.names[i], flat = true, fill = Ui.Pale.copy(alpha = .35f),
                                stroke = Ui.Navy.copy(alpha = .12f), textColor = Ui.Navy, radius = 18.dp,
                                icon = rememberVectorPainter(UiIcons.Add)) { plan.setCount(i, "1") }
                        }
                    }
                }
            }
            if (!wide) {
                Divider(line)
                LessonActions(valid, dismiss, manual, confirm, wide = false)
            }
        }
    }
}

@Composable
private fun LessonActions(valid: Boolean, dismiss: () -> Unit, manual: () -> Unit, confirm: () -> Unit,
                          wide: Boolean) {
    Row(if (wide) Modifier else Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        DialogButton(stringResource(R.string.student_manual_input), enabled = valid, onClick = manual)
        if (!wide) Spacer(Modifier.weight(1f))
        DialogButton(stringResource(R.string.action_cancel), onClick = dismiss)
        DialogButton(stringResource(R.string.action_ok), primary = true, enabled = valid, onClick = confirm)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LessonRegion(plan: LessonPlan, i: Int, labels: Array<String>, wide: Boolean) {
    val name = plan.names[i]
    val shape = RoundedCornerShape(15.dp)
    FlowRow(Modifier.fillMaxWidth().background(Ui.Navy.copy(alpha = if (Ui.night) .045f else .025f), shape)
        .border(1.dp, Ui.Navy.copy(alpha = .1f), shape).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), maxItemsInEachRow = if (wide) 2 else 1) {
        Row(Modifier.weight(1f).heightIn(min = if (plan.affection || wide) 44.dp else 50.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BText(name, 14.5f, Ui.Navy, Modifier.weight(1f), FontWeight.SemiBold, padding = NoPadding, maxLines = 2)
            NumberField(plan.counts[i], { plan.setCount(i, it) }, stringResource(R.string.lesson_count_label, name),
                LessonPlan.rules, Modifier.width(96.dp), framed = false)
        }
        if (!plan.affection) Box(Modifier.weight(1f).align(Alignment.CenterVertically)
            .padding(bottom = if (wide) 0.dp else 12.dp)) {
            RewardTiers(name, labels, plan.rewards[i]) { plan.rewards[i] = it }
        }
    }
}

private val dayTiers = listOf(Color(0xFF51657A), Color(0xFF1769A9), Color(0xFF915900), Color(0xFF7545A6))
private val nightTiers = listOf(Color(0xFFB9C9DD), Color(0xFF83BCFF), Color(0xFFFFCA44), Color(0xFFB99BFF))

@Composable
private fun RewardTiers(name: String, labels: Array<String>, choices: Set<String>, change: (Set<String>) -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val colors = if (Ui.night) nightTiers else dayTiers
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        LessonPlan.tiers.forEachIndexed { index, tier ->
            val selected = tier in choices
            val progress by animateFloatAsState(if (selected) 1f else 0f, tween(140), label = "tier")
            val tone = colors[index]
            val ink = lerp(Ui.Navy.copy(alpha = .55f), tone, progress)
            val border = lerp(Ui.Navy.copy(alpha = .16f), tone.copy(alpha = .48f), progress)
            val description = stringResource(R.string.lesson_tier_label, name, labels[index])
            Row(Modifier.weight(1f).heightIn(min = 32.dp).clip(shape)
                .background(tone.copy(alpha = progress * if (Ui.night) .16f else .09f)).border(1.dp, border, shape)
                .toggleable(selected, role = Role.Checkbox) { change(if (it) choices + tier else choices - tier) }
                .semantics { contentDescription = description },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Spacer(Modifier.size(5.5.dp).background(ink.copy(alpha = .15f + .85f * progress), CircleShape))
                BText(labels[index], 12f, ink, weight = FontWeight.SemiBold, padding = PaddingValues(start = 4.dp))
            }
        }
    }
}
