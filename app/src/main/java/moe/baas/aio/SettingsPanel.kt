package moe.baas.aio

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** WebUI-style collapsible sections sharing one unsaved configuration draft. */
class SettingsPanel(private val context: Context, private val profileId: String, state: Bundle? = null,
                    catalog: ConfigCatalog = ConfigCatalog(context)) {
    init { ManagedMode.attach(context) }
    private val form = ConfigForm(context, profileId, state?.takeIf { it.containsKey("baseline") }, catalog)
    private val expanded = mutableStateListOf<Int>().apply { state?.getIntegerArrayList("expanded")?.let { addAll(it) } }
    private val manualPanels = mutableMapOf<String, ManualTaskPanel>()
    private val restored = state
    private var searchQuery by mutableStateOf(state?.getString("searchQuery").orEmpty())
    val searching get() = searchQuery.isNotBlank()
    val dirty get() = form.dirty
    private fun manual(title: String) = manualPanels.getOrPut(title) {
        ManualTaskPanel(context as Activity, profileId, title, restored?.getBundle(title)) { form.dirty }
    }

    /** [scrollTo] receives the y offset of [focusGroup]'s card the first time it is laid out. */
    @Composable
    fun Content(modifier: Modifier = Modifier, focusGroup: Int? = null, scrollTo: ((Int) -> Unit)? = null) {
        val query = searchQuery.trim()
        val matches = remember(query, if (query.isEmpty()) 0 else form.stamp) {
            (0 until form.catalog.groups.length()).map { form.matchingFields(it, query) }
        }
        val other = remember(query) { form.matchingOtherFields(query) }
        Column(modifier) {
            ConfigSearchBar(Modifier.fillMaxWidth().item())
            val groups = form.catalog.groups
            val activityTitle = context.getString(R.string.section_activity)
            var shownCount = 0
            for (group in 0 until groups.length()) {
                val title = groups.getJSONObject(group).getString("title")
                val matched = matches[group]
                val groupMatches = !searching || title.contains(query, ignoreCase = true)
                val wakeMatches = title == "设备配置" && (groupMatches || context.getString(R.string.managed_wake_before_run).contains(query, ignoreCase = true))
                val showDeviceSettings = wakeMatches
                val globals: @Composable () -> Unit = {
                    if (wakeMatches) ManagedWakeSetting()
                }
                if (matched.isNotEmpty() || showDeviceSettings) {
                    shownCount++
                    Section(title, group, focusGroup, scrollTo, forceOpen = searching) {
                        val extras: Map<String, @Composable () -> Unit> = when {
                            title == "关卡推图与剧情" && groupMatches -> mapOf(
                                "manual_boss" to { manual("推图").Content() },
                                "main_story_regions" to { manual("剧情").Content() },
                            )
                            showDeviceSettings -> mapOf("screenshot_interval" to {
                                Column {
                                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ui.Divider))
                                    globals()
                                }
                            })
                            else -> emptyMap()
                        }
                        form.Fields(matched, extras)
                        if (showDeviceSettings && matched.none { it.getString("key") == "screenshot_interval" }) globals()
                    }
                }
                if (title == "编队配置" && (!searching || activityTitle.contains(query, ignoreCase = true))) {
                    shownCount++
                    Section(activityTitle, groups.length(), focusGroup, scrollTo, forceOpen = searching) { manual("活动图").Content() }
                }
            }
            val otherTitle = context.getString(R.string.section_other_features)
            if (!searching || otherTitle.contains(query, ignoreCase = true)) {
                shownCount++
                Section(otherTitle, groups.length() + 1, focusGroup, scrollTo, forceOpen = searching) { manual("其他功能").Content() }
            }
            if (other.isNotEmpty()) {
                shownCount++
                Section(ConfigCatalog.OTHER, form.catalog.otherSection, focusGroup, scrollTo, forceOpen = searching) { form.Fields(other, emptyMap()) }
            }
            if (searching && shownCount == 0) BText(context.getString(R.string.settings_search_empty), 12.5f, Ui.Muted, Modifier.fillMaxWidth().item())
        }
    }

    @Composable
    private fun ConfigSearchBar(modifier: Modifier) {
        var focused by remember { mutableStateOf(false) }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        Row(modifier.field(focused), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_search), null, Modifier.padding(horizontal = 10.dp).size(16.dp),
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(if (focused) Ui.Blue else Ui.Muted))
            BInput(searchQuery, { searchQuery = it }, Modifier.weight(1f).height(38.dp).onFocusChanged { focused = it.isFocused },
                hint = context.getString(R.string.settings_search_hint), size = 12.5f, framed = false,
                keyboard = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { keyboard?.hide(); focus.clearFocus() }))
            if (searchQuery.isNotEmpty()) Ui.Quiet {
                Box(Modifier.size(32.dp, 38.dp).clip(RoundedCornerShape(12.dp)).clickable { searchQuery = "" }
                    .semantics { contentDescription = context.getString(R.string.log_clear_search) }, contentAlignment = Alignment.Center) {
                    BText("×", 18f, Ui.Muted, padding = NoPadding)
                }
            }
        }
    }

    @Composable
    fun FloatingDirtyBar(modifier: Modifier = Modifier, onSaved: () -> Unit = {}) {
        AnimatedVisibility(dirty, modifier = modifier,
            enter = slideInVertically(tween(200)) { it / 2 } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(160)) { it / 2 } + fadeOut(tween(140))) {
            val valid = form.valid
            val shape = RoundedCornerShape(14.dp)
            Row(Modifier.fillMaxWidth().softShadow(6.dp, shape, .12f).background(Ui.CardHi, shape)
                .border(1.dp, (if (valid) Ui.Blue else Ui.Danger).copy(alpha = .45f), shape)
                .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val status = if (valid) context.getString(R.string.settings_unsaved_changes, maxOf(1, form.changeCount))
                    else context.getString(R.string.settings_unsaved_invalid)
                BText(status,
                    11.5f, if (valid) Ui.Navy else Ui.Danger, Modifier.weight(1f), weight = FontWeight.Medium, padding = NoPadding, maxLines = 2)
                Spacer(Modifier.width(8.dp))
                BButton(context.getString(R.string.config_undo), flat = true, minHeight = 32.dp, minWidth = 0.dp,
                    padding = PaddingValues(horizontal = 10.dp)) { form.reset() }
                Spacer(Modifier.width(6.dp))
                BButton(context.getString(R.string.action_save), primary = true, flat = true, minHeight = 32.dp, minWidth = 0.dp,
                    padding = PaddingValues(horizontal = 12.dp), enabled = form.canEdit && form.dirty && valid) {
                    try {
                        form.save()
                        onSaved()
                        manualPanels.values.forEach { it.refreshProfile() }
                        Toast.makeText(context, context.getString(R.string.status_saved), Toast.LENGTH_SHORT).show()
                    } catch (error: Exception) {
                        UiTheme.dialog(context).setMessage(error.message ?: context.getString(R.string.config_save_failed)).setPositiveButton(context.getString(R.string.action_ok), null).show()
                    }
                }
            }
        }
    }

    @Composable
    private fun ManagedWakeSetting() {
        DeviceSwitch(context.getString(R.string.managed_wake_before_run), ManagedMode.wakeBeforeRun,
            enabled = !TaskRuntime.isActive, helpKey = "managed_wake_before_run", change = ::setManagedWake)
    }

    @Composable
    private fun DeviceSwitch(label: String, checked: Boolean, enabled: Boolean = true, helpKey: String? = null,
                             change: (Boolean) -> Unit) {
        val fieldAlpha = if (enabled) 1f else .55f
        Ui.Quiet {
            Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
                .clickable(enabled = enabled) { change(!checked) }.padding(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    BText(label, 12.5f, modifier = Modifier.weight(1f, fill = false).alpha(fieldAlpha), padding = NoPadding)
                    if (helpKey != null) HelpTip(helpKey, label = label)
                }
                CompactSwitch(checked, label, Modifier.size(42.dp, 36.dp).alpha(fieldAlpha), enabled = enabled) {
                    change(it)
                }
            }
        }
    }

    private fun setManagedWake(value: Boolean) {
        try { ManagedMode.setWakeBeforeRun(value) }
        catch (error: Exception) {
            UiTheme.dialog(context).setMessage(error.message ?: context.getString(R.string.settings_failed)).setPositiveButton(context.getString(R.string.action_ok), null).show()
        }
    }

    @Composable
    private fun Section(title: String, id: Int, focusGroup: Int?, scrollTo: ((Int) -> Unit)?, forceOpen: Boolean = false, content: @Composable () -> Unit) {
        val open = forceOpen || id in expanded
        val reported = remember { booleanArrayOf(false) }
        BCard(Modifier.item().then(if (id == focusGroup && scrollTo != null) Modifier.onGloballyPositioned {
            if (!reported[0]) { reported[0] = true; scrollTo(it.positionInParent().y.toInt()) }
        } else Modifier), padding = PaddingValues(start = 12.dp, end = 8.dp)) {
            Ui.Quiet {
                Row(Modifier.fillMaxWidth().height(50.dp).softShadow(3.dp, RoundedCornerShape(14.dp), 0.08f).background(Ui.Card, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !forceOpen) { if (!expanded.remove(id)) expanded.add(id) }
                    .semantics { contentDescription = context.getString(R.string.accessibility_section_state, title, context.getString(if (open) R.string.accessibility_expanded else R.string.accessibility_collapsed)) },
                    verticalAlignment = Alignment.CenterVertically) {
                    BText(title, 13f, weight = FontWeight.Bold, padding = NoPadding, modifier = Modifier.weight(1f))
                    Chevron(open, Modifier.width(24.dp).fillMaxHeight())
                }
            }
            AnimatedVisibility(open, enter = expandVertically(tween(160)) + fadeIn(tween(160)), exit = shrinkVertically(tween(140)) + fadeOut(tween(140))) {
                Column(Modifier.fillMaxWidth().padding(top = 4.dp, end = 4.dp, bottom = 8.dp)) { content() }
            }
        }
    }

    fun refreshEnabled() { form.refreshEnabled() }
    fun reloadIfClean() { form.reloadIfClean(); manualPanels.values.forEach { it.refreshProfile() } }
    fun saveState() = form.saveState().apply { putString("searchQuery", searchQuery); putIntegerArrayList("expanded", ArrayList(expanded)); manualPanels.forEach { (title, panel) -> putBundle(title, panel.saveState()) } }
}
