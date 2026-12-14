package moe.baas.aio

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Tag colours; tag names come from the settings catalog, unknown tags use the neutral colour. */
private val tagColors = mapOf(
    "咖啡厅" to Color(0xffdb2777), "社团" to Color(0xff16a34a), "日程" to Color(0xff9333ea), "奖励" to Color(0xffd97706),
    "邮箱" to Color(0xff0284c7), "竞技" to Color(0xffdc2626), "商店" to Color(0xff4f46e5), "制造" to Color(0xffea580c),
    "通缉" to Color(0xffdc2626), "总力战" to Ui.Blue, "交流会" to Color(0xff0d9488), "演习" to Color(0xffea580c), "活动" to Color(0xffc026d3),
)

class ScheduleRowModel(event: JSONObject, val interval: String, val tag: String?, time: String, state: Int) {
    var nextText by mutableStateOf(time)
    var nextState by mutableStateOf(state)
    val name = event.getString("func_name")
    val title = event.getString("event_name")
    val enabled = event.getBoolean("enabled")
    val priority = event.optInt("priority")
    private val seconds = event.optDouble("interval")

    fun matches(event: JSONObject) = name == event.getString("func_name") && title == event.getString("event_name") &&
        enabled == event.getBoolean("enabled") && priority == event.optInt("priority") && seconds == event.optDouble("interval")
}

/**
 * The bordered schedule table (header + rows). Reordering mirrors ScheduleDrag: long-press the
 * handle, move only among rows with the same enabled state, animate neighbours (160ms decelerate),
 * auto-scroll within 48dp of the viewport edges, save only on a drop inside the list.
 */
@Composable
fun ScheduleTable(
    rows: List<ScheduleRowModel>,
    draggable: Boolean,
    scroll: ScrollState,
    viewport: () -> LayoutCoordinates?,
    stateColor: (Int) -> Color,
    onConfigure: (String) -> Unit,
    onRunNow: (String) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onReorder: (List<String>) -> Boolean,
    onDragging: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(16.dp)
    // The old panel had a 1dp stroke, but its full-width children painted over it (clipToOutline), so the stroke never showed.
    Column(modifier.fillMaxWidth().softShadow(6.dp, shape, 0.10f).clip(shape).background(Ui.Card)) {
        Row(Modifier.fillMaxWidth().background(Ui.Pale).padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (draggable) Spacer(Modifier.width(24.dp))
            BText("#", 10f, Ui.Muted, Modifier.width(24.dp), padding = NoPadding, align = TextAlign.Center)
            BText(context.getString(R.string.schedule_column_task_interval), 10f, Ui.Muted, Modifier.weight(1f))
            Row(Modifier.width(102.dp)) {
                Spacer(Modifier.width(24.dp))
                BText(context.getString(R.string.schedule_column_next), 10f, Ui.Muted, Modifier.width(78.dp))
            }
            BText(context.getString(R.string.schedule_column_enabled), 10f, Ui.Muted, Modifier.width(42.dp), padding = NoPadding, align = TextAlign.Center)
            BText(context.getString(R.string.schedule_column_settings), 10f, Ui.Muted, Modifier.width(30.dp), padding = NoPadding, align = TextAlign.Center)
        }
        val byName = remember(rows) { rows.associateBy { it.name } }
        val names = remember(rows) { rows.map { it.name } }
        val order = remember(names) { names.toMutableStateList() }
        val heights = remember { mutableStateMapOf<String, Int>() }
        val offsets = remember(names) { mutableMapOf<String, Animatable<Float, *>>() }
        fun offset(name: String) = offsets.getOrPut(name) { Animatable(0f) }
        var dragging by remember { mutableStateOf<String?>(null) }
        var before by remember { mutableStateOf(emptyList<String>()) }
        var pointerRootY by remember { mutableFloatStateOf(0f) }
        var touchInRow by remember { mutableFloatStateOf(0f) }
        var listCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
        val scope = rememberCoroutineScope()
        val density = LocalDensity.current
        // Grow the measured prefix as rows approach the viewport. Keep measured rows for
        // scrolling back, and reserve the minimum height of each remaining row and divider.
        val rowHeight = with(density) { 66.dp.roundToPx() + 1.dp.roundToPx() }
        var prepared by remember(scroll) { mutableIntStateOf(6) }
        val needed by remember(scroll, rowHeight) {
            derivedStateOf { (scroll.value + scroll.viewportSize) / rowHeight + 2 }
        }
        fun top(name: String): Int = order.takeWhile { it != name }.sumOf { heights[it] ?: rowHeight }
        fun listY(): Float = pointerRootY - (listCoords?.positionInRoot()?.y ?: 0f)
        fun move() {
            val card = dragging ?: return
            val from = order.indexOf(card)
            val y = listY()
            var target = from
            var top = 0
            order.forEachIndexed { i, name ->
                val height = heights[name] ?: rowHeight
                val center = top + height / 2f
                top += height
                if (byName[name]?.enabled != byName[card]?.enabled) return@forEachIndexed
                if (i < from && y < center) target = minOf(target, i)
                if (i > from && y > center) target = maxOf(target, i)
            }
            if (target == from) return
            // Every row crossed by the dragged card moves by exactly the card's height.
            val height = (heights[card] ?: rowHeight).toFloat()
            val delta = if (from < target) height else -height
            order.removeAt(from); order.add(target, card)
            for (i in minOf(from, target)..maxOf(from, target)) {
                if (i == target) continue
                val anim = offset(order[i])
                scope.launch {
                    anim.snapTo(anim.value + delta)
                    anim.animateTo(0f, tween(160, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
                }
            }
        }
        fun finish(drop: Boolean) {
            val y = listY()
            val inside = y >= 0 && y <= order.sumOf { heights[it] ?: rowHeight }
            val after = order.toList()
            if (after != before && (!drop || !inside || !onReorder(after))) {
                order.clear(); order.addAll(before)
            }
            scope.launch { offsets.values.forEach { it.snapTo(0f) } }
            dragging = null; onDragging(false)
        }
        // Edge auto-scroll while dragging.
        LaunchedEffect(dragging) {
            if (dragging == null) return@LaunchedEffect
            val edge = with(density) { 48.dp.toPx() }; val step = with(density) { 6.dp.toPx() }
            while (dragging != null) {
                withFrameNanos { }
                val bounds = viewport() ?: continue
                val topY = bounds.positionInRoot().y; val bottomY = topY + bounds.size.height
                val direction = when { pointerRootY < topY + edge -> -1; pointerRootY > bottomY - edge -> 1; else -> 0 }
                if (direction != 0 && (if (direction < 0) scroll.canScrollBackward else scroll.canScrollForward)) {
                    scroll.dispatchRawDelta(direction * step); move()
                }
            }
        }
        Box(Modifier.fillMaxWidth().onGloballyPositioned { listCoords = it }) {
            Column(Modifier.fillMaxWidth()) {
                val count = if (dragging != null) order.size else minOf(maxOf(prepared, needed), order.size)
                if (count > prepared) androidx.compose.runtime.SideEffect { prepared = count }
                order.take(count).forEach { name ->
                    val row = byName[name] ?: return@forEach
                    key(name) {
                        var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                        TaskRow(row, draggable, stateColor, onConfigure, onRunNow, onToggle,
                            Modifier.onSizeChanged { heights[name] = it.height }
                                .graphicsLayer { translationY = offset(name).value; alpha = if (dragging == name) .28f else 1f },
                            handle = if (!draggable) Modifier else Modifier.onGloballyPositioned { handleCoords = it }
                                .pointerInput(name, rows) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { at ->
                                            if (dragging == null) {
                                                before = order.toList(); dragging = name; onDragging(true)
                                                val root = handleCoords?.positionInRoot()?.y ?: 0f
                                                pointerRootY = root + at.y
                                                touchInRow = pointerRootY - (listCoords?.positionInRoot()?.y ?: 0f) - top(name)
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            if (dragging == name) {
                                                pointerRootY = (handleCoords?.positionInRoot()?.y ?: 0f) + change.position.y
                                                move()
                                            }
                                        },
                                        onDragEnd = { if (dragging == name) finish(drop = true) },
                                        onDragCancel = { if (dragging == name) finish(drop = false) },
                                    )
                                })
                    }
                }
                if (count < order.size) Spacer(Modifier.height(with(density) { (rowHeight * (order.size - count)).toDp() }))
            }
            // Drag shadow: an opaque copy of the row under the finger.
            dragging?.let { name -> byName[name]?.let { row ->
                // Lifted card: springs up to 1.035x with a deep soft shadow; the slot below stays as a faint ghost.
                val lift = remember(name) { androidx.compose.animation.core.Animatable(0f) }
                val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
                LaunchedEffect(name) {
                    haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    lift.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 600f))
                }
                val liftShape = RoundedCornerShape(14.dp)
                TaskRow(row, draggable, stateColor, {}, {}, { _, _ -> }, Modifier.zIndex(1f).clearAndSetSemantics {}
                    .graphicsLayer { translationY = listY() - touchInRow; val sc = 1f + .035f * lift.value; scaleX = sc; scaleY = sc }
                    .softShadow(18.dp * lift.value, liftShape, 0.30f).clip(liftShape)
                    .border(1.5.dp, Ui.Blue.copy(alpha = .55f * lift.value), liftShape))
            } }
        }
    }
}

@Composable
private fun TaskRow(
    row: ScheduleRowModel, draggable: Boolean, stateColor: (Int) -> Color,
    onConfigure: (String) -> Unit, onRunNow: (String) -> Unit, onToggle: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier, handle: Modifier = Modifier,
) {
    val context = LocalContext.current
    val title = row.title
    val fade = if (row.enabled) 1f else .5f
    Column(modifier.fillMaxWidth().background(Ui.Card)) {
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 66.dp).padding(horizontal = 6.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            if (draggable) Box(handle.size(24.dp, 48.dp).semantics { contentDescription = context.getString(R.string.accessibility_reorder_task, title) }, contentAlignment = Alignment.Center) {
                BText("⠿", 20f, Ui.Muted, padding = NoPadding)
            }
            BText(row.priority.toString(), 11f, Ui.Muted, Modifier.width(24.dp).alpha(fade), padding = NoPadding, align = TextAlign.Center)
            Column(Modifier.weight(1f).alpha(fade).padding(horizontal = 4.dp)) {
                BText(title, 13f, weight = FontWeight.Medium, padding = PaddingValues(bottom = 4.dp), maxLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    row.tag?.let { label ->
                        val color = tagColors[label] ?: Ui.Muted
                        BText(label, 9f, color, Modifier.padding(end = 5.dp).background(color.copy(alpha = 0x18 / 255f), RoundedCornerShape(4.dp)),
                            padding = PaddingValues(horizontal = 4.dp, vertical = 2.dp))
                    }
                    BText(row.interval, 10f, Ui.Muted, padding = NoPadding, maxLines = 1)
                }
            }
            Row(Modifier.width(102.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp, 44.dp).clip(RoundedCornerShape(6.dp)).clickable { onRunNow(row.name) }
                    .semantics { contentDescription = context.getString(R.string.accessibility_run_task_now, title) }, contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_bolt), null, Modifier.size(16.dp), tint = Color(0xFFD99B12))
                }
                BText(row.nextText, 10.5f, stateColor(row.nextState), Modifier.width(78.dp), padding = PaddingValues(horizontal = 2.dp), maxLines = 2)
            }
            CompactSwitch(row.enabled, context.getString(R.string.accessibility_enable_task, title), Modifier.size(42.dp, 44.dp)) { value ->
                onToggle(row.name, value)
            }
            Box(Modifier.size(30.dp, 44.dp).clickable(remember { MutableInteractionSource() }, null) { onConfigure(row.name) }
                .semantics { contentDescription = context.getString(R.string.accessibility_configure_task, title) }, contentAlignment = Alignment.Center) {
                BText("⚙\uFE0E", 20f, Ui.Muted, padding = NoPadding)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ui.Border))
    }
}
