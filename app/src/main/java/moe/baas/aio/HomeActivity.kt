package moe.baas.aio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.zIndex
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Application shell; device IO and the upstream task engine remain shared. */
class HomeActivity : PreviewActivity() {
    override val fullscreenPreview = false
    override val createPreviewIfMissing = false
    override val landscapeCutoutPadding = 0
    private val store by lazy { ProfileStore(this) }
    private var coreReady by mutableStateOf(false)
    private var selectedProfile by mutableStateOf<ProfileStore.Profile?>(null)
    private var profiles by mutableStateOf(emptyList<ProfileStore.Profile>())
    private val settingsPanels = mutableStateMapOf<String, SettingsPanel>()
    private var restoredSettings: Bundle? = null
    private var exportingFailureFrame: String? = null
    internal var page by mutableStateOf(HomeTab.HOME)
    private var renderedPage: HomeTab? = null
    /** Bumped by renderPage(); page content keyed on it is rebuilt like the old removeAllViews(). */
    private var renders by mutableIntStateOf(0)
    private var pendingScroll = 0
    private var scheduleKeyValue = ""
    private var scheduleRows by mutableStateOf(emptyList<ScheduleRowModel>())
    private val catalog by lazy { ConfigCatalog(applicationContext).also { it.otherFields } }
    private var scheduleTotal by mutableIntStateOf(0)
    private var scheduleEnabled by mutableIntStateOf(0)
    private var scheduleSaved by mutableStateOf(false)
    private var scheduleDragging = false
    private var eventPoll: Job? = null
    private val pagePositions = mutableMapOf<HomeTab, Int>()
    /** v3: every tab keeps its own scroll state (tabs animate side by side, so they cannot share one). */
    private val scrolls = androidx.compose.runtime.mutableStateMapOf<HomeTab, ScrollState>()
    private fun scrollOf(name: HomeTab) = scrolls.getOrPut(name) { ScrollState(0) }
    private val pageScroll get() = scrollOf(page)
    private var viewport: LayoutCoordinates? = null
    private lateinit var secondaryPages: PaneHost
    private var restoredSecondaryPages: Bundle? = null
    private var profileNames = emptyMap<String, String>()
    private var taskNames = emptyMap<String, String>()
    private var taskFilter by mutableStateOf(TaskFilter.ALL)
    private var sortByTime by mutableStateOf(false)
    private var homeSortByTime by mutableStateOf(true)
    private data class HomeTask(val title: String, val time: String, val state: Int)
    private var homeTasks by mutableStateOf(emptyList<HomeTask>())
    private var homeTotal by mutableIntStateOf(0)
    private val scheduleHandler = Handler(Looper.getMainLooper())
    private var visible = false
    private var firstResume = true
    private val pollSchedule = object : Runnable {
        override fun run() {
            if (!visible) return
            if (coreReady) {
                refreshPreviewState()
                if (secondaryPages.pages.isEmpty()) when (page) {
                    HomeTab.HOME, HomeTab.SCHEDULE -> pollEvents()
                    HomeTab.MANAGED -> LiveTask.tick++
                    else -> Unit
                }
            }
            scheduleHandler.postDelayed(this, 2000)
        }
    }
    // Python may hold the event lock while persisting a schedule. Never wait for it on
    // the UI thread during a poll. A navigation or edit cancels the pending result.
    private fun pollEvents() {
        val profile = selectedProfile ?: return
        if (scheduleDragging || eventPoll?.isActive == true) return
        eventPoll = lifecycleScope.launch {
            val events = withContext(Dispatchers.IO) {
                runCatching { store.events(profile) }.getOrNull()
            } ?: return@launch
            if (!visible || scheduleDragging || secondaryPages.pages.isNotEmpty() || profile != selectedProfile) return@launch
            when (page) {
                HomeTab.HOME -> refreshHomeTasks(events)
                HomeTab.SCHEDULE -> buildSchedule(events)
                else -> Unit
            }
        }
    }
    private var logQuery by mutableStateOf("")
    private var logLevel by mutableIntStateOf(0)
    private var followLogs by mutableStateOf(true)
    private val logModel = LogModel()
    private var managedHistoryExpanded by mutableStateOf(false)
    private var managedRevision by mutableIntStateOf(0)
    private var previewAvailable by mutableStateOf(false)
    private var previewGameRunning by mutableStateOf(false)
    private var shizuku by mutableStateOf(ShizukuAccess.State.MISSING)
    private var choosingProfile by mutableStateOf(false)
    private var lastTaskNotice = TaskRuntime.snapshot
    private val changed: (String) -> Unit = { snapshot ->
        if (coreReady && !isDestroyed) {
            // Task/managed transitions can open or close the game (managed stop closes it); re-check
            // the real foreground package instead of trusting the optimistic gameRunning=true.
            refreshPreviewState()
            settingsPanels[selectedProfile?.id]?.takeIf { page == HomeTab.SETTINGS }?.refreshEnabled()
            if (snapshot != lastTaskNotice) {
                lastTaskNotice = snapshot
                showUtilityResult(snapshot)
            }
        }
    }
    private fun showUtilityResult(snapshot: String) {
        val state = JSONObject(snapshot)
        val result = state.optJSONObject("progress") ?: return
        if (result.optString("manualTask") != "de_clothes") return
        when (state.optString("state")) {
            "completed" -> UiNotice.show(this, getString(R.string.declothes_completed))
            "stopped" -> UiNotice.show(this, getString(R.string.declothes_stopped))
            "failed" -> {
                val logs = result.optJSONArray("log")
                val reason = result.optString("error").ifBlank {
                    if (logs == null) getString(R.string.error_see_logs) else (logs.length() - 1 downTo 0).asSequence()
                        .map { logs.getJSONObject(it) }.firstOrNull { it.optInt("level") >= 3 }
                        ?.optString("message") ?: getString(R.string.error_see_logs)
                }.trim().lineSequence().last().substringAfter("De-clothes error ")
                UiNotice.show(this, getString(R.string.declothes_failed, reason), error = true)
            }
        }
    }
    override fun onShizukuState(state: ShizukuAccess.State) {
        shizuku = state // Compose updates the access card without resetting the page scroll.
    }
    override fun onPreviewGameState(running: Boolean) { previewGameRunning = running }
    override fun onPreviewState(available: Boolean) {
        previewAvailable = available
        if (!available) previewGameRunning = false
        surfaceHost.getChildAt(0)?.visibility = if (available) View.VISIBLE else View.INVISIBLE
    }

    override fun onCreate(state: Bundle?) {
        ManagedMode.attach(this)
        LiveTask.start()
        coreReady = !CoreUpdater.needsStartupCheck(this)
        page = HomeTab.restore(state?.getString("page"))
        restoredSettings = state?.getBundle("settingsPanels")
        exportingFailureFrame = state?.getString("exportingFailureFrame")
        restoredSecondaryPages = state?.getBundle("secondaryPages")
        taskFilter = TaskFilter.restore(state?.getString("taskFilter")); sortByTime = state?.getBoolean("sortByTime") ?: false
        homeSortByTime = state?.getBoolean("homeSortByTime")
            ?: getPreferences(MODE_PRIVATE).getBoolean("homeSortByTime", true)
        logQuery = state?.getString("logQuery") ?: ""; logLevel = state?.getInt("logLevel") ?: 0
        followLogs = state?.getBoolean("followLogs") ?: true
        managedHistoryExpanded = false
        super.onCreate(state)
        TaskRuntime.observe(changed)
        if (!coreReady) CoreUpdater.testPending(this) { passed, error ->
            if (isFinishing || isDestroyed) return@testPending
            if (passed) {
                initializePages()
                coreReady = true
                UiNotice.show(this, getString(R.string.update_core_applied))
            } else UiTheme.dialog(this).setTitle(getString(R.string.update_not_applied)).setMessage(error ?: getString(R.string.update_rolled_back))
                .setPositiveButton(getString(R.string.action_restart)) { _, _ -> safely { CoreUpdater.restart(this) } }.setCancelable(false).show()
        }
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putString("page", page.name); state.putString("taskFilter", taskFilter.name); state.putBoolean("sortByTime", sortByTime)
        state.putBoolean("homeSortByTime", homeSortByTime)
        state.putString("logQuery", logQuery); state.putInt("logLevel", logLevel); state.putBoolean("followLogs", followLogs)
        state.putString("exportingFailureFrame", exportingFailureFrame)
        if (::secondaryPages.isInitialized) state.putBundle("secondaryPages", secondaryPages.save())
        state.putBundle("settingsPanels", Bundle().apply {
            restoredSettings?.let { putAll(it) }
            settingsPanels.forEach { (id, panel) -> putBundle(id, panel.saveState()) }
        })
        super.onSaveInstanceState(state)
    }
    override fun createContentView(): View {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        surface().apply { setZOrderOnTop(false); visibility = View.INVISIBLE; contentDescription = getString(R.string.accessibility_game_preview) }
        secondaryPages = PaneHost(this) { renderPage(keepScroll = true) }
        arrangeWindow(resources.configuration)
        if (coreReady) initializePages()
        return ComposeView(this).apply {
            setPadding(dp(12), dp(4), dp(12), dp(8))
            setContent { Ui.Ripples {
                if (coreReady) Root()
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Ui.Blue)
                        Spacer(Modifier.height(12.dp))
                        BText(getString(R.string.update_core_checking), 13f, Ui.Muted)
                    }
                }
            } }
        }
    }
    private fun initializePages() {
        // Start parsing while Compose builds the first frame. No hidden tab needs to be
        // composed, and the pending-core check has already finished before we reach here.
        if (page == HomeTab.HOME) lifecycleScope.launch(Dispatchers.IO) {
            runCatching { catalog }
        }
        renderPage()
        if (page == HomeTab.HOME) prefetchManagedResources()
        secondaryPages.restore(restoredSecondaryPages)
        restoredSecondaryPages = null
    }
    private fun surface() = surfaceHost.getChildAt(0) as android.view.SurfaceView
    private fun dp(value: Int) = UiTheme.dp(this, value)
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        arrangeWindow(newConfig)
        if (coreReady && ::secondaryPages.isInitialized) renderPage(keepScroll = true)
    }
    private fun arrangeWindow(config: Configuration) {
        if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.requestApplyInsets()
    }
    override fun startActivity(intent: Intent) {
        if (::secondaryPages.isInitialized && resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && secondaryPages.handles(intent)) {
            secondaryPages.open(intent)
        } else super.startActivity(intent)
    }
    @Deprecated("Platform back API")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (!::secondaryPages.isInitialized || !secondaryPages.back()) super.onBackPressed()
    }

    // ---------------------------------------------------------------- data (former renderPage)

    private fun renderPage(keepScroll: Boolean = false, available: List<ProfileStore.Profile> = store.initialize()) {
        eventPoll?.cancel()
        val renderedBefore = renderedPage
        if (renderedPage != page && renderedPage == HomeTab.SCHEDULE) pagePositions[HomeTab.SCHEDULE] = pageScroll.value
        var previousScroll = if (keepScroll) pageScroll.value
            else if (renderedPage != page) pagePositions[page] ?: 0 else 0
        val selected = store.selected(available)
        selectedProfile = selected
        profiles = available
        profileNames = profiles.associate { it.id to it.name }
        val events = if (page == HomeTab.LOGS) JSONArray() else store.events(selected)
        if (page != HomeTab.LOGS) taskNames = ManualTasks.names + (0 until events.length()).associate {
            events.getJSONObject(it).let { e -> e.getString("func_name") to e.getString("event_name") }
        }
        if (page == HomeTab.SCHEDULE && scheduleKeyValue.isNotEmpty() && !scheduleKeyValue.startsWith("${selected.id}|")) {
            previousScroll = 0; pagePositions.remove(HomeTab.SCHEDULE)
        }
        renderedPage = page
        when (page) {
            HomeTab.HOME -> refreshHomeTasks(events)
            HomeTab.SCHEDULE -> buildSchedule(events)
            HomeTab.SETTINGS -> settingsPanels.getOrPut(selected.id) {
                SettingsPanel(this, selected.id, restoredSettings?.getBundle(selected.id), catalog)
            }
            HomeTab.MANAGED, HomeTab.LOGS -> Unit
        }
        pendingScroll = previousScroll
        // Re-render of the same tab (profile switch etc.) starts at the top like the original; switching
        // tabs keeps each tab where the user left it.
        if (!keepScroll && renderedBefore == page && pageScroll.value != previousScroll) scrolls[page] = ScrollState(previousScroll)
        renders++
    }
    private fun buildSchedule(events: JSONArray) {
        val indices = scheduleIndices(events)
        val key = scheduleKey(events, indices)
        val dates = taskDateFormat()
        if (key == scheduleKeyValue) {
            // Keep the existing row and drag state. Only a changed label/color invalidates its row.
            scheduleRows.forEachIndexed { i, row ->
                val event = events.getJSONObject(indices[i])
                row.event.put("next_tick", event.opt("next_tick"))
                row.nextText = scheduleTime(event, dates)
                row.nextState = nextRunState(event)
            }
            return
        }
        scheduleKeyValue = key
        scheduleTotal = events.length()
        scheduleEnabled = (0 until events.length()).count { events.getJSONObject(it).getBoolean("enabled") }
        scheduleSaved = false
        val intervals = java.text.DecimalFormat("0.##")
        scheduleRows = indices.map { index ->
            val event = events.getJSONObject(index)
            ScheduleRowModel(event, formatInterval(event.optDouble("interval"), intervals), catalog.tag(event.getString("func_name")),
                scheduleTime(event, dates), nextRunState(event))
        }
    }
    private fun scheduleIndices(events: JSONArray): List<Int> {
        val now = System.currentTimeMillis() / 1000.0
        return (0 until events.length()).filter { index ->
            val enabled = events.getJSONObject(index).getBoolean("enabled")
            taskFilter.matches(enabled)
        }.sortedWith(Comparator { a, b ->
            val first = events.getJSONObject(a); val second = events.getJSONObject(b)
            val active = second.getBoolean("enabled").compareTo(first.getBoolean("enabled"))
            if (active != 0) active else TaskOrder.compare(first.optDouble("next_tick", 0.0), first.optDouble("priority"),
                second.optDouble("next_tick", 0.0), second.optDouble("priority"), now, sortByTime)
        })
    }
    private fun scheduleKey(events: JSONArray, indices: List<Int>): String {
        // Exclude next_tick: task completion normally needs only a text/color update.
        val shape = JSONArray()
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            shape.put(JSONArray(listOf("func_name", "event_name", "enabled", "priority", "interval").map { event.opt(it) }))
        }
        return "${selectedProfile?.id}|$taskFilter|$sortByTime|$shape|$indices"
    }
    // Confined to the main thread. Reuse the formatter for the entire batch.
    private fun taskDateFormat() = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    private fun scheduleTime(event: JSONObject, dates: SimpleDateFormat): String {
        val tick = event.optDouble("next_tick", 0.0)
        if (tick <= 0) return getString(R.string.schedule_due)
        val remaining = tick - System.currentTimeMillis() / 1000.0
        val relative = when {
            remaining <= 0 -> getString(R.string.schedule_due)
            remaining < 3600 -> getString(R.string.time_minutes_later, kotlin.math.ceil(remaining / 60).toInt())
            remaining < 86400 -> getString(R.string.time_hours_later, (remaining / 3600).toInt())
            else -> getString(R.string.time_days_later, (remaining / 86400).toInt())
        }
        val date = dates.format(Date((tick * 1000).toLong()))
        return "$date\n$relative"
    }
    private fun nextRun(event: JSONObject, dates: SimpleDateFormat, now: Double): String {
        val tick = event.optDouble("next_tick", 0.0)
        if (tick <= now) return getString(R.string.schedule_due)
        return dates.format(Date((tick * 1000).toLong()))
    }
    private fun nextRunState(event: JSONObject, now: Double = System.currentTimeMillis() / 1000.0): Int {
        if (!event.getBoolean("enabled")) return 2
        val remaining = event.optDouble("next_tick", 0.0) - now
        return when { remaining <= 0 -> 0; remaining < 3600 -> 1; else -> 2 }
    }
    private fun stateColor(state: Int) = when (state) {
        0 -> Ui.DeepBlue
        1 -> Ui.Blue
        else -> Ui.Muted
    }
    private fun refreshHomeTasks(events: JSONArray) {
        try {
            val now = System.currentTimeMillis() / 1000.0
            val enabled = (0 until events.length()).map { events.getJSONObject(it) }
                .filter { it.getBoolean("enabled") }
                .sortedWith(Comparator { a, b ->
                    TaskOrder.compare(a.optDouble("next_tick", 0.0), a.optDouble("priority"),
                        b.optDouble("next_tick", 0.0), b.optDouble("priority"), now, homeSortByTime)
                })
            // Compare just what the list renders, including due/soon transitions.
            val dates = taskDateFormat()
            homeTasks = enabled.map { HomeTask(it.getString("event_name"), nextRun(it, dates, now), nextRunState(it, now)) }
            homeTotal = events.length()
        } catch (_: Exception) {
            // Keep the current list if the core is momentarily rewriting its schedule.
        }
    }
    private fun formatInterval(seconds: Double, format: java.text.DecimalFormat): String {
        if (seconds < 0) return getString(R.string.schedule_once)
        val value = when { seconds >= 86400 -> seconds / 86400; seconds >= 3600 -> seconds / 3600; seconds >= 60 -> seconds / 60; else -> seconds }
        val unit = when { seconds >= 86400 -> getString(R.string.time_days); seconds >= 3600 -> getString(R.string.time_hours); seconds >= 60 -> getString(R.string.time_minutes); else -> getString(R.string.time_seconds) }
        return format.format(value) + " " + unit
    }
    private fun startTask(task: String) {
        CoreUpdater.requireCanStart()
        check(!TaskRuntime.isActive && !TaskRuntime.isProbeRunning && !ManagedMode.enabled) { getString(R.string.task_stop_managed_first) }
        if (!ensureShizukuReady()) return
        val selected = store.selected(); check(selected.runnable) { getString(R.string.server_not_supported) }
        startForegroundService(Intent(this, TaskService::class.java).setAction(TaskService.START)
            .putExtra("task", task).putExtra("profileId", selected.id))
    }
    /** Instant tab switch: prepare target data, flip `page`, keep other tabs composed (no AnimatedContent / no key(renders)). */
    private fun switchPage(name: HomeTab) {
        if (page == name) return
        if (renderedPage == HomeTab.SCHEDULE) pagePositions[HomeTab.SCHEDULE] = scrollOf(HomeTab.SCHEDULE).value
        eventPoll?.cancel()
        // Saving a server change in settings also updates profile metadata.
        if (page == HomeTab.SETTINGS) {
            profiles = store.initialize()
            selectedProfile = store.selected(profiles)
            profileNames = profiles.associate { it.id to it.name }
        }
        prepareTab(name)
        page = name
        renderedPage = name
    }
    /** Load only what the target tab needs so the first frame of a newly visited tab is already filled. */
    private fun prepareTab(name: HomeTab) {
        // Profile edits, selection and onResume all refresh this snapshot via renderPage.
        val selected = selectedProfile ?: return
        when (name) {
            HomeTab.HOME -> {
                val events = store.events(selected)
                taskNames = ManualTasks.names + (0 until events.length()).associate {
                    events.getJSONObject(it).let { e -> e.getString("func_name") to e.getString("event_name") }
                }
                refreshHomeTasks(events)
            }
            HomeTab.SCHEDULE -> {
                val events = store.events(selected)
                if (scheduleKeyValue.isNotEmpty() && !scheduleKeyValue.startsWith("${selected.id}|")) {
                    pagePositions.remove(HomeTab.SCHEDULE); scrolls[HomeTab.SCHEDULE] = ScrollState(0)
                }
                buildSchedule(events)
            }
            HomeTab.SETTINGS -> settingsPanels.getOrPut(selected.id) {
                SettingsPanel(this, selected.id, restoredSettings?.getBundle(selected.id), catalog)
            }
            HomeTab.MANAGED -> managedRevision++ // refresh failure history / selection labels
            HomeTab.LOGS -> Unit
        }
    }

    // ---------------------------------------------------------------- layout

    @Composable
    private fun Root() {
        val configLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        // Decide from the real window shape too: on some devices (singleTask + configChanges, fullscreen
        // 20:9) the Configuration seen by Compose can lag the rotation, which left the portrait 16:9 preview
        // spanning the whole landscape window.
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val landscape = if (constraints.hasBoundedWidth && constraints.hasBoundedHeight) maxWidth > maxHeight else configLandscape
            if (landscape) Row(Modifier.fillMaxSize().testTag("home-landscape")) {
                PreviewPanel(true, Modifier.weight(1f).fillMaxHeight().testTag("preview-pane"))
                ContentHost(Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp))
            } else Column(Modifier.fillMaxSize()) {
                PreviewPanel(false, Modifier.fillMaxWidth())
                ContentHost(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }

    @Composable
    private fun PreviewAction(icon: androidx.compose.ui.graphics.painter.Painter, label: String,
                              enabled: Boolean, onClick: () -> Unit) {
        BButton("", Modifier.size(36.dp), flat = true,
            enabled = enabled, disabledAlpha = .45f, minHeight = 36.dp, minWidth = 0.dp,
            padding = NoPadding, radius = 18.dp, icon = icon, description = label, onClick = onClick)
    }

    @Composable
    private fun PreviewPanel(landscape: Boolean, modifier: Modifier) {
        val selected = selectedProfile ?: return
        val active = TaskRuntime.isActive
        Column(modifier) {
            Row(Modifier.fillMaxWidth().homeItem(), verticalAlignment = Alignment.CenterVertically) {
                if (!landscape) HaloBrand(Modifier.padding(start = 2.dp, end = 8.dp))
                Box(Modifier.weight(1f).padding(end = 6.dp)) {
                    var width by remember { mutableIntStateOf(0) }
                    BButton("${selected.name} ▾", Modifier.fillMaxWidth().height(32.dp).onGloballyPositioned { width = it.size.width },
                        flat = true, minHeight = 32.dp, start = true, radius = 16.dp, padding = PaddingValues(horizontal = 14.dp),
                        description = getString(R.string.profile_choose)) { choosingProfile = true }
                    if (choosingProfile) ProfilePopup(selected, with(LocalDensity.current) { width.toDp() })
                }
                BButton(getString(R.string.profile_manage), Modifier.size(48.dp, 32.dp), flat = true, minHeight = 32.dp, minWidth = 0.dp, padding = NoPadding, radius = 16.dp) {
                    safely { startActivity(Intent(this@HomeActivity, ProfileActivity::class.java)) }
                }
            }
            val gameShown = previewAvailable && previewGameRunning
            Box((if (landscape) Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp) else Modifier.fillMaxWidth().padding(start = 3.dp, top = 6.dp, end = 3.dp).aspectRatio(16 / 9f))
                .softShadow(10.dp, RoundedCornerShape(16.dp), 0.22f)
                .background(if (gameShown) Ui.Pale else Color(0xFF060B14), RoundedCornerShape(16.dp))) {
                SurfaceHost(surfaceHost, Modifier.fillMaxSize())
                // A SurfaceView ignores Compose clipping, so round its corners by painting the backdrop over them.
                Box(Modifier.fillMaxSize().roundedMask(16.dp, Ui.BgTop))
                if (!previewAvailable) {
                    val ready = shizuku == ShizukuAccess.State.READY
                    Box(Modifier.fillMaxSize().then(if (!ready) Modifier.clickable(remember { MutableInteractionSource() }, null) { requestShizukuAccess() } else Modifier),
                        contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(44.dp).drawBehind {
                                drawCircle(Color.White.copy(alpha = .22f), size.minDimension / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                                drawCircle(Ui.PreviewRing.copy(alpha = .5f), size.minDimension / 2 - 7.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
                            })
                            BText(if (ready) getString(R.string.preview_game_not_started) else "${shizuku.label}\n${shizuku.action}", 13f, Color(0xFFB8C7D6), align = TextAlign.Center)
                        }
                    }
                }
                if (landscape) androidx.compose.material3.Text(statusText, Modifier.padding(8.dp).background(Color(0x99060B14), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp), style = textStyle(11f, Color.White), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val buttonHeight = if (landscape) 32.dp else 34.dp
            Row(Modifier.fillMaxWidth().homeItem().padding(start = if (landscape) 8.dp else 0.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                PreviewAction(painterResource(R.drawable.ic_fullscreen), getString(R.string.preview_expand), previewAvailable) {
                    safely { startActivity(Intent(this@HomeActivity, PreviewActivity::class.java)) }
                }
                PreviewAction(painterResource(R.drawable.ic_play), getString(R.string.preview_start_game),
                    !previewGameRunning && !active && !ManagedMode.enabled && selected.runnable) {
                    val profile = store.selected()
                    safely { launchPreviewGame(profile.gamePackage) }
                }
                PreviewAction(painterResource(R.drawable.ic_power), getString(R.string.preview_close_game),
                    !active && previewAvailable) { safely { closePreviewGame() } }
                captureEnabled?.let { CaptureButton(34.dp, it, Modifier.size(34.dp)) { captureFrame() } }
                Spacer(Modifier.weight(1f))
                if (takeoverVisible) BButton(takeoverText, Modifier.height(buttonHeight), flat = true,
                    enabled = takeoverEnabled, disabledText = Ui.Blue, minHeight = buttonHeight,
                    minWidth = 0.dp, radius = 17.dp, padding = PaddingValues(horizontal = 8.dp)) { onTakeover() }
                BButton(getString(R.string.preview_panel_off), Modifier.height(buttonHeight), flat = true,
                    minHeight = buttonHeight, minWidth = 0.dp, radius = 17.dp,
                    padding = PaddingValues(horizontal = 8.dp), description = getString(R.string.preview_panel_off)) { closePhysicalDisplay() }
            }
        }
    }

    @Composable
    private fun ProfilePopup(selected: ProfileStore.Profile, width: androidx.compose.ui.unit.Dp) {
        val list = remember { store.list() }
        Popup(popupPositionProvider = remember { DropPosition(0, false) }, onDismissRequest = { choosingProfile = false },
            properties = PopupProperties(focusable = true)) {
            val shape = RoundedCornerShape(14.dp)
            Column(Modifier.width(width).softShadow(12.dp, shape, 0.2f).background(Ui.Card, shape).border(1.dp, Ui.Border, shape).clip(shape).padding(4.dp)) {
                list.forEach { profile ->
                    val on = profile.id == selected.id
                    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 40.dp).background(if (on) Ui.Pale else Color.Transparent, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp))
                        .clickable { choosingProfile = false; safely { store.select(profile.id); renderPage() } }
                        .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        BText(profile.name, 12f, if (on) Ui.Blue else Ui.Navy, Modifier.weight(1f), padding = NoPadding, maxLines = 1)
                        Spacer(Modifier.width(6.dp))
                        ServerBadge(profile.server)
                    }
                }
            }
        }
    }

    @Composable
    private fun ContentHost(modifier: Modifier) {
        Box(modifier) {
            val top = secondaryPages.pages.lastOrNull()
            if (top != null) androidx.compose.runtime.key(top) { top.PaneRoot() }
            else Column(Modifier.fillMaxSize()) {
                val focus = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                LaunchedEffect(page) {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                }
                // Keep-alive: once a tab has been visited it stays composed (SaveableStateHolder + alpha).
                // Switching is an instant show/hide — no slide, no key(renders) teardown, scroll retained.
                val holder = rememberSaveableStateHolder()
                // Include a first visit in this frame. Waiting for SideEffect alone leaves a blank frame.
                val visited = remember { mutableStateListOf(page) }
                val tabs = if (page in visited) visited else visited + page
                SideEffect { if (page !in visited) visited.add(page) }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    for (tab in tabs) {
                        val selected = tab == page
                        androidx.compose.runtime.key(tab) {
                            holder.SaveableStateProvider(tab.name) {
                                Box(Modifier.fillMaxSize().zIndex(if (selected) 1f else 0f)
                                    .graphicsLayer { alpha = if (selected) 1f else 0f }
                                    .then(if (selected) Modifier else Modifier.focusProperties { canFocus = false }
                                        .clearAndSetSemantics {}.pointerInput(Unit) {
                                        // Alpha hides drawing only; consume before hidden child gestures run.
                                        awaitPointerEventScope {
                                            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                        }
                                    })) {
                                    CompositionLocalProvider(LocalTabSelected provides selected) {
                                        if (tab == HomeTab.LOGS) Column(Modifier.fillMaxSize().padding(vertical = 4.dp)) { LogPage() }
                                        else {
                                            val scroll = scrollOf(tab)
                                            Column(Modifier.fillMaxSize()
                                                .then(if (tab == HomeTab.SCHEDULE) Modifier.onGloballyPositioned { if (selected) viewport = it } else Modifier)
                                                .fadingScrollbar(scroll).verticalScroll(scroll).padding(top = 4.dp,
                                                    bottom = if (tab == HomeTab.SETTINGS && settingsPanels[selectedProfile?.id]?.dirty == true) 88.dp else 10.dp)) {
                                                when (tab) {
                                                    HomeTab.HOME -> HomePage()
                                                    HomeTab.MANAGED -> ManagedPage()
                                                    HomeTab.SCHEDULE -> SchedulePage()
                                                    HomeTab.SETTINGS -> SettingsPage()
                                                    HomeTab.LOGS -> Unit // rendered separately without the outer scroll container
                                                }
                                            }
                                        }
                                        if (tab == HomeTab.SETTINGS) settingsPanels[selectedProfile?.id]?.FloatingDirtyBar(
                                            Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                TabBar(page, Modifier.padding(horizontal = 3.dp, vertical = 4.dp)) { name -> safely { switchPage(name) } }
            }
        }
    }

    // ---------------------------------------------------------------- 主页

    @Composable
    private fun HomePage() {
        val selected = selectedProfile ?: return
        val snapshot = LiveTask.snapshot
        HeroCard(Modifier.homeItem(), active = TaskRuntime.isActive) {
            val runtimeState = TaskRuntime.state
            var state = when (runtimeState) {
                "starting" -> getString(R.string.status_starting); "running" -> getString(R.string.status_executing); "pausing" -> getString(R.string.status_pausing); "paused" -> getString(R.string.status_paused_takeover)
                "stopping" -> getString(R.string.status_stopping); "failed" -> getString(R.string.status_task_failed_logs); "completed" -> getString(R.string.status_cycle_completed); else -> getString(R.string.status_standby)
            }
            val progress = JSONObject(snapshot).optJSONObject("progress")
            if (runtimeState == "running" && progress?.optString("phase") == "idle") state = getString(R.string.status_wait_next_task)
            val currentTask = progress?.optString("currentTask")?.takeIf { it.isNotBlank() && it != "null" }
            val taskLabel = currentTask?.let { "$state · ${ManualTasks.displayName(it, taskNames)}" } ?: state
            val runningId = progress?.optString("profile")?.substringAfterLast('/')
            val runningName = profileNames[runningId] ?: selected.name
            val next = progress?.optDouble("nextWakeAt", Double.NaN) ?: Double.NaN
            val dot = when (runtimeState) { "failed" -> Color(0xFFFF6B75); "running", "starting" -> Color(0xFF3EE6A8); "paused", "pausing" -> Color(0xFFFFC857); else -> Color.White }
            val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
            StatusChip(if (TaskRuntime.isActive) runningName else selected.name, dot, pulse = runtimeState == "running" || runtimeState == "starting",
                Modifier.padding(start = 2.dp, top = 2.dp))
            RollingText(taskLabel, 20f, Color.White, FontWeight.Bold, Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp))
            BText(if (TaskRuntime.isActive) getString(R.string.profile_running, runningName) +
                (if (next.isFinite()) getString(R.string.profile_next_execution_suffix, SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date((next * 1000).toLong()))) else "")
                else getString(R.string.profile_enabled_tasks, selected.server, homeTasks.size), 12f, Color.White.copy(alpha = .78f), Modifier.fillMaxWidth(), maxLines = 1)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                HeroButton(getString(R.string.action_start), Modifier.weight(1f).homeItem(), solid = true,
                    enabled = !TaskRuntime.isActive && !ManagedMode.enabled && selected.runnable && !TaskRuntime.isProbeRunning) {
                    haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); safely { startTask("core_profile") }
                }
                HeroButton(getString(R.string.action_stop_task), Modifier.weight(1f).homeItem(), solid = false, enabled = TaskRuntime.isActive || ManagedMode.enabled) {
                    haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    safely { if (ManagedMode.enabled) ManagedMode.stop() else if (TaskRuntime.isActive) startService(Intent(this@HomeActivity, TaskService::class.java).setAction(TaskService.STOP)) }
                }
            }
        }
        Caption(getString(R.string.tasks_enabled_summary, homeTasks.size, homeTotal), Modifier.homeItem()) {
            SortToggle(homeSortByTime) {
                homeSortByTime = it
                getPreferences(MODE_PRIVATE).edit().putBoolean("homeSortByTime", homeSortByTime).apply()
                eventPoll?.cancel()
                refreshHomeTasks(store.events(selected))
            }
        }
        Column(Modifier.fillMaxWidth().homeItem()) {
            BCard(Modifier.homeItem()) {
                val enabled = homeTasks
                if (enabled.isEmpty()) {
                    BText(getString(R.string.tasks_none_enabled), 14f, Ui.Muted, Modifier.fillMaxWidth().homeItem())
                    BButton(getString(R.string.tasks_go_schedule), Modifier.fillMaxWidth().homeItem()) { safely { page = HomeTab.SCHEDULE; renderPage() } }
                }
                enabled.forEachIndexed { index, event ->
                    if (index > 0) Box(Modifier.padding(start = 22.dp)) { Divider() }
                    val due = event.state == 0
                    val color = stateColor(event.state)
                    Row(Modifier.fillMaxWidth().homeItem().animateContentSize(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.padding(start = 2.dp, end = 10.dp).size(10.dp).background(color.copy(alpha = .18f), CircleShape).padding(2.5.dp).background(color, CircleShape))
                        Column(Modifier.weight(1f)) {
                            BText(event.title, 14f, weight = FontWeight.Medium, modifier = Modifier.fillMaxWidth(), padding = PaddingValues(top = 6.dp, bottom = 1.dp))
                            BText(getString(R.string.task_next_execution, event.time), 11f, color, Modifier.fillMaxWidth(),
                                weight = if (due) FontWeight.Bold else FontWeight.Normal, padding = PaddingValues(bottom = 6.dp))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SortToggle(byTime: Boolean, change: (Boolean) -> Unit) =
        BButton(if (byTime) getString(R.string.sort_next_execution) else getString(R.string.sort_execution_order), flat = true) { safely { change(!byTime) } }

    // ---------------------------------------------------------------- 托管

    @Composable
    private fun ManagedPage() {
        managedRevision
        val snapshot = LiveTask.snapshot
        val list = profiles
        HeroCard(Modifier.homeItem(), active = ManagedMode.enabled && TaskRuntime.isActive) {
            val value = JSONObject(snapshot).optJSONObject("progress")
            val runningId = value?.optString("profile")?.substringAfterLast('/')
            val name = list.firstOrNull { it.id == runningId }?.name
            val status = if (ManagedMode.enabled && TaskRuntime.isActive) {
                when (TaskRuntime.state) { "paused" -> getString(R.string.managed_paused); "pausing" -> getString(R.string.status_pausing); "stopping" -> getString(R.string.managed_stopping); else -> getString(R.string.managed_executing) }
            } else when {
                ManagedMode.phase.startsWith("托管停止") -> getString(R.string.managed_stopped)
                ManagedMode.phase == "等待手动重试" -> getString(R.string.status_wait_tasks)
                else -> ManagedMode.phase
            }
            val next = ManagedMode.nextWakeAt
            val nextName = list.firstOrNull { it.id == ManagedMode.nextProfileId }?.name
            val detail = when {
                ManagedMode.enabled && TaskRuntime.isActive && name != null -> getString(R.string.profile_running, name)
                ManagedMode.enabled && next > 0 -> getString(R.string.task_next_execution, nextName?.let { "$it · " }.orEmpty() + SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(next)))
                else -> getString(R.string.managed_selected_count, ManagedMode.selectedIds().size)
            }
            StatusChip(if (ManagedMode.enabled) getString(R.string.managed_active) else getString(R.string.tab_managed), if (ManagedMode.enabled) Color(0xFF3EE6A8) else Color.White,
                pulse = ManagedMode.enabled && TaskRuntime.isActive, Modifier.padding(start = 2.dp, top = 2.dp))
            RollingText(status, 20f, Color.White, FontWeight.Bold, Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp))
            BText(detail, 12f, Color.White.copy(alpha = .78f), Modifier.fillMaxWidth(), maxLines = 1)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                HeroButton(getString(R.string.managed_start), Modifier.weight(1f).homeItem(), solid = true,
                    enabled = !ManagedMode.enabled && !TaskRuntime.isActive && !TaskRuntime.isProbeRunning) {
                    safely {
                        if (!ManagedMode.canSchedule()) {
                            startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                android.net.Uri.parse("package:$packageName")))
                        } else if (ensureShizukuReady()) ManagedMode.start()
                    }
                }
                HeroButton(getString(R.string.managed_stop), Modifier.weight(1f).homeItem(), solid = false, enabled = ManagedMode.enabled) { safely { ManagedMode.stop(); refreshPreviewState() } }
            }
        }
        Caption(getString(R.string.managed_profiles), Modifier.homeItem())
        val selectedIds = ManagedMode.selectedIds().toSet()
        list.forEach { managedProfile ->
            BCard(Modifier.homeItem()) {
                Box(Modifier.fillMaxWidth().homeItem()) {
                    Column(Modifier.fillMaxWidth().homeItem()) {
                        BText(managedProfile.name, 14f, modifier = Modifier.fillMaxWidth().padding(end = 44.dp).homeItem())
                        ProfileResources(managedProfile, managedProfile.id in selectedIds, Modifier.fillMaxWidth().homeItem())
                    }
                    CompactSwitch(managedProfile.id in selectedIds, getString(R.string.accessibility_manage_profile, managedProfile.name), Modifier.align(Alignment.CenterEnd).size(44.dp, 44.dp), enabled = managedProfile.runnable) { checked ->
                        ManagedMode.select(managedProfile.id, checked); managedRevision++
                        if (checked) resourceRoll[managedProfile.id] = true else resourceRoll.remove(managedProfile.id)
                    }
                }
            }
        }
        val history = ManagedMode.failureHistory()
        Ui.Quiet {
            Row(Modifier.fillMaxWidth().homeItem().defaultMinSize(minHeight = 48.dp).background(Ui.Card, RoundedCornerShape(14.dp)).border(1.dp, Ui.Border, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                .padding(start = 8.dp)
                .clickable { managedHistoryExpanded = !managedHistoryExpanded; managedRevision++ }, verticalAlignment = Alignment.CenterVertically) {
                BText(getString(R.string.failure_history), 12f, Ui.Muted)
                BText(getString(R.string.history_count, history.length()), 11f, Ui.Muted, Modifier.weight(1f))
                Chevron(managedHistoryExpanded, Modifier.size(24.dp, 44.dp))
            }
        }
        androidx.compose.animation.AnimatedVisibility(managedHistoryExpanded,
            enter = androidx.compose.animation.expandVertically(tween(240)) + androidx.compose.animation.fadeIn(tween(200)),
            exit = androidx.compose.animation.shrinkVertically(tween(200)) + androidx.compose.animation.fadeOut(tween(150))) {
            BCard(Modifier.homeItem()) { FailureHistory(history, list) }
        }
    }

    @Composable
    private fun FailureHistory(history: JSONArray, list: List<ProfileStore.Profile>) {
        val states = list.associate { it.id to ManagedMode.recovery(it.id) }
        if (history.length() > 0) BButton(getString(R.string.action_clear), Modifier.size(48.dp, 32.dp), flat = true, textSize = 11f, minWidth = 0.dp, minHeight = 32.dp, stroke = null) {
            safely { ManagedMode.clearFailureHistory(); managedRevision++ }
        }
        val seen = mutableSetOf<String>()
        if (history.length() == 0) BText(getString(R.string.history_empty), 12f, Ui.Muted)
        else for (index in history.length() - 1 downTo 0) {
            val entry = history.getJSONObject(index)
            val id = entry.optString("profileId").ifBlank { list.firstOrNull { it.name == entry.optString("profile") }?.id.orEmpty() }
            val latest = !entry.optBoolean("simulated") && id.isNotEmpty() && seen.add(id)
            val retryable = latest && states[id]?.length()?.let { it > 0 } == true
            val date = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(entry.getLong("time")))
            Divider()
            Ui.Quiet {
                Column(Modifier.fillMaxWidth().background(Ui.Card, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))
                    .clickable { safely { showFailure(entry, date) } }.padding(horizontal = 4.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BText(entry.optString("profile"), 12f, modifier = Modifier.weight(1f), weight = FontWeight.Bold, padding = PaddingValues(end = 8.dp), maxLines = 1)
                        BText(date, 10f, Ui.Muted, padding = NoPadding)
                    }
                    val result = entry.optString("result")
                    val color = when {
                        result == "重试已取消" -> Ui.Muted
                        result.contains("成功") -> Ui.Success
                        result.contains("挂起") || result.contains("停止") -> Ui.Danger
                        else -> Ui.Blue
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BText(result, 11f, color, Modifier.weight(1f), padding = PaddingValues(top = 4.dp, bottom = 2.dp))
                        if (retryable) BButton(getString(R.string.failure_try_now), Modifier.size(84.dp, 34.dp), flat = true, minWidth = 0.dp, minHeight = 34.dp,
                            enabled = ManagedMode.enabled && !TaskRuntime.isActive, disabledAlpha = .45f) {
                            safely { ManagedMode.retryProfile(id); managedRevision++ }
                        }
                    }
                    val reason = entry.optString("error").trim().lineSequence().lastOrNull().orEmpty()
                    BText(reason.take(240), 11f, Ui.Muted, padding = NoPadding, maxLines = 2)
                }
            }
        }
    }

    private fun column() = UiTheme.column(this)
    private fun text(value: String, size: Float = 14f, color: Int = UiTheme.navy) = UiTheme.text(this, value, size, color)
    /** Failure record dialog: unchanged platform AlertDialog. */
    private fun showFailure(entry: JSONObject, date: String) {

                    val task = entry.optString("task")
                    val phase = when (entry.optString("phase")) {
                        "restoring" -> getString(R.string.failure_phase_restoring)
                        "executing" -> getString(R.string.failure_phase_executing)
                        "initializing" -> getString(R.string.failure_phase_initializing)
                        "managed" -> getString(R.string.failure_phase_managed)
                        "planning" -> getString(R.string.failure_phase_planning)
                        else -> ""
                    }
                    fun timestamp(key: String): String? = entry.optDouble(key, 0.0).takeIf { it > 0 }?.let {
                        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                            .format(java.util.Date((it * 1000).toLong()))
                    }
                    fun elapsed(key: String): String? = entry.optDouble(key, -1.0).takeIf { it >= 0 }?.let {
                        val seconds = it.toLong()
                        if (seconds < 60) getString(R.string.duration_seconds, seconds) else getString(R.string.duration_minutes_seconds, seconds / 60, seconds % 60)
                    }
                    val frame = entry.optJSONObject("frame")
                    val image = FailureFrames.file(this@HomeActivity, frame)?.takeIf { it.isFile }
                    val frameStatus = when (frame?.optString("status")) {
                        "capture_failed" -> if (image != null) getString(R.string.failure_frame_stale) else getString(R.string.failure_frame_unavailable)
                        "available" -> if (image != null) getString(R.string.failure_frame_last) else getString(R.string.failure_frame_missing)
                        "not_captured" -> getString(R.string.failure_frame_not_captured)
                        else -> getString(R.string.failure_frame_legacy)
                    }
                    val frameTime = frame?.optDouble("time", 0.0)?.takeIf { it > 0 }
                    val detail = listOfNotNull(
                        getString(R.string.failure_profile, entry.optString("profile")), getString(R.string.failure_record_time, date), getString(R.string.failure_result, entry.optString("result")),
                        timestamp("startedAt")?.let { getString(R.string.failure_started_at, it) },
                        timestamp("failedAt")?.let { getString(R.string.failure_failed_at, it) },
                        elapsed("elapsedSeconds")?.let { getString(R.string.failure_elapsed, it) },
                        phase.takeIf { it.isNotBlank() }?.let { getString(R.string.failure_phase, it) },
                        task.takeIf { it.isNotBlank() }?.let { getString(R.string.failure_task, ManualTasks.displayName(it, ManualTasks.names)) },
                        timestamp("taskStartedAt")?.let { getString(R.string.failure_task_started_at, it) },
                        elapsed("taskElapsedSeconds")?.let { getString(R.string.failure_task_elapsed, it) },
                        entry.optString("context").takeIf { it.isNotBlank() }?.let { getString(R.string.failure_context, it) },
                        getString(R.string.failure_frame_status, frameStatus),
                        frameTime?.let { getString(R.string.failure_frame_time, SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date((it * 1000).toLong()))) },
                        frameTime?.let { captured -> entry.optDouble("failedAt", 0.0).takeIf { it >= captured }
                            ?.let { getString(R.string.failure_frame_before_error, (it - captured).toLong()) } },
                        frame?.takeIf { it.has("ageMs") }?.let { getString(R.string.failure_frame_age, it.optLong("ageMs") / 1000) },
                        frame?.optString("error")?.takeIf { it.isNotBlank() }?.let { getString(R.string.failure_capture_error, it) },
                        frame?.optString("saveError")?.takeIf { it.isNotBlank() }?.let { getString(R.string.failure_image_save_error, it) },
                        getString(R.string.failure_error, entry.optString("error"))).joinToString("\n")
                    val contents = column().apply {
                        setPadding(dp(20), dp(12), dp(20), dp(12))
                        addView(text(detail, 13f, UiTheme.navy).apply { setTextIsSelectable(true) })
                        if (image != null) {
                            val bitmap = android.graphics.BitmapFactory.decodeFile(image.absolutePath)
                            if (bitmap != null) addView(ImageView(this@HomeActivity).apply {
                                setImageBitmap(bitmap); adjustViewBounds = true
                                contentDescription = getString(R.string.accessibility_last_game_frame)
                                setPadding(0, dp(12), 0, 0)
                                setOnClickListener {
                                    UiTheme.dialog(this@HomeActivity).setTitle(getString(R.string.failure_last_frame))
                                        .setView(ImageView(this@HomeActivity).apply {
                                            setImageBitmap(bitmap); adjustViewBounds = true
                                        }).setPositiveButton(getString(R.string.action_close), null).show()
                                }
                            }, LinearLayout.LayoutParams(-1, -2))
                        }
                    }
                    val dialog = UiTheme.dialog(this@HomeActivity).setTitle(getString(R.string.failure_record))
                        .setView(ScrollView(this@HomeActivity).apply { addView(contents) }).setPositiveButton(getString(R.string.action_close), null)
                        .setNeutralButton(getString(R.string.action_copy)) { _, _ ->
                            getSystemService(android.content.ClipboardManager::class.java)
                                .setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.failure_clipboard_label), detail))
                        }
                    if (image != null) dialog.setNegativeButton(getString(R.string.action_save_image)) { _, _ ->
                        safely {
                            exportingFailureFrame = image.name
                            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("image/png")
                                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "BAAS-${image.name}"), 301)
                        }
                    }
                    dialog.show()

    }

    // A missing entry means still loading. A successful read can itself contain unscanned values.
    private val resourceState = mutableStateMapOf<String, Map<String, Pair<String, String>>>()

    // Warm only the first few cards, without composing a hidden tab or loading pictures.
    // The visible page always revalidates. A late warm-up must never overwrite that result.
    private fun prefetchManagedResources() {
        val candidates = profiles.take(4)
        val selected = ManagedMode.selectedIds().toSet()
        lifecycleScope.launch {
            for (profile in candidates) {
                if (page != HomeTab.HOME) break
                val show = profile.id in selected
                if (!show) continue
                val initial = withContext(Dispatchers.IO) {
                    val config = resourceConfig(profile) ?: return@withContext null
                    readResources(config)
                } ?: continue
                if (page != HomeTab.HOME || profile !in profiles) break
                if (profile.id !in resourceState) resourceState[profile.id] = initial
            }
        }
    }

    private fun resourceConfig(profile: ProfileStore.Profile) =
        runCatching { JSONObject(File(profile.path, "config.json").readText()) }.getOrNull()

    /** Profiles whose resource row was just switched on: the next appearance plays the digit-wheel intro once. */
    private val resourceRoll = mutableStateMapOf<String, Boolean>()
    private fun apRecoveryTime(profile: ProfileStore.Profile): String? {
        val data = runCatching { JSONObject(File(profile.path, "config.json").readText()).optJSONObject("ap") }.getOrNull()
            ?: return null
        val count = data.optLong("count", -1)
        val scanned = data.optDouble("time", 0.0)
        if (count < 0 || !scanned.isFinite() || scanned <= 0) return null
        val max = data.optLong("max", -1)
        if (max < 24) return null
        val now = System.currentTimeMillis()
        val fullAt = ((scanned + (max - count).coerceAtLeast(0) * 360.0) * 1000).toLong()
        if (count >= max || fullAt <= now) return null
        val date = Date(fullAt)
        val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val tomorrow = java.util.Calendar.getInstance().apply { timeInMillis = now; add(java.util.Calendar.DAY_OF_YEAR, 1) }
        val day = when (dayFormat.format(date)) {
            dayFormat.format(Date(now)) -> getString(R.string.time_today)
            dayFormat.format(tomorrow.time) -> getString(R.string.time_tomorrow)
            else -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(date)
        }
        return getString(R.string.ap_full_at, day, SimpleDateFormat("HH:mm", Locale.getDefault()).format(date))
    }
    private fun readResources(config: JSONObject): Map<String, Pair<String, String>> {
        val readings = HashMap<String, Pair<String, String>>()
        val counts = NumberFormat.getIntegerInstance(Locale.CHINA)
        val scannedAt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        fun update(key: String, data: JSONObject?, label: String, format: (Long, JSONObject) -> String) {
            val count = data?.optLong("count", -1) ?: -1
            val time = data?.optDouble("time", 0.0) ?: 0.0
            val valid = count >= 0 && time.isFinite() && time > 0
            val value = if (valid) format(count, requireNotNull(data)) else "—"
            val detail = if (valid) getString(R.string.resource_detail, label, counts.format(count), scannedAt.format(Date((time * 1000).toLong()))) else getString(R.string.resource_not_scanned, label)
            readings[key] = value to detail
        }
        update("ap", config.optJSONObject("ap"), getString(R.string.currency_ap)) { count, data ->
            val max = data.optLong("max", -1)
            if (max >= 24 && count < max) {
                val elapsed = (System.currentTimeMillis() / 1000.0 - data.optDouble("time")).coerceAtLeast(0.0)
                val recovered = (elapsed / 360).toLong().coerceAtMost(max - count)
                "${count + recovered}/$max"
            } else if (max >= 24) "$count/$max" else count.toString()
        }
        update("credits", config.optJSONObject("creditpoints"), getString(R.string.currency_credits)) { count, _ ->
            when {
                count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
                count >= 1_000 -> String.format(Locale.US, "%.1fK", count / 1_000.0)
                else -> counts.format(count)
            }
        }
        update("gems", config.optJSONObject("pyroxene"), getString(R.string.currency_gems)) { count, _ -> counts.format(count) }
        return readings
    }
    @Composable
    private fun ProfileResources(profile: ProfileStore.Profile, show: Boolean, modifier: Modifier) {
        val scope = rememberCoroutineScope()
        var apTip by remember(profile.id) { mutableStateOf<Pair<Long, String>?>(null) }
        LaunchedEffect(apTip) {
            if (apTip != null) { kotlinx.coroutines.delay(2000); apTip = null }
        }
        Column(modifier) {
            BText(profile.server, 11f, Ui.Muted)
            if (show) {
                val readings = resourceState[profile.id]
                if (LocalTabSelected.current) LaunchedEffect(LiveTask.tick, profile.id) {
                    val fresh = withContext(Dispatchers.IO) { resourceConfig(profile)?.let(::readResources) }
                    // A writer can briefly leave config.json unreadable. Retain the last good values.
                    if (fresh != null || readings == null) resourceState[profile.id] = fresh.orEmpty()
                }
                Row(Modifier.fillMaxWidth().padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    val pending = ManagedMode.resourceRefreshPending(profile.id)
                    val progress = JSONObject(LiveTask.snapshot).optJSONObject("progress")
                    val refreshing = TaskRuntime.isActive && progress?.optString("currentTask") == "refresh_resources" &&
                        progress.optString("profile").substringAfterLast('/') == profile.id
                    val canRefresh = profile.runnable && !pending && !refreshing && !TaskRuntime.isProbeRunning &&
                        (ManagedMode.enabled || !TaskRuntime.isActive)
                    Box(Modifier.size(24.dp).clip(CircleShape).clickable(enabled = canRefresh,
                        role = androidx.compose.ui.semantics.Role.Button) {
                        safely { if (ensureShizukuReady()) ManagedMode.requestResourceRefresh(profile.id) }
                    }.semantics {
                        contentDescription = when { refreshing -> getString(R.string.resource_refreshing); pending -> getString(R.string.resource_refresh_pending); else -> getString(R.string.resource_refresh) }
                    }, contentAlignment = Alignment.Center) {
                        if (pending || refreshing) CircularProgressIndicator(Modifier.size(11.dp), color = Ui.Muted, strokeWidth = 1.dp)
                        else Icon(Icons.Rounded.Refresh, null, Modifier.size(14.dp), tint = Ui.Muted.copy(alpha = if (canRefresh) 1f else .4f))
                    }
                    ResourceReveal(readings != null, Modifier.weight(1f)) {
                        ResourceChips(listOf(Triple("ap", R.drawable.currency_icon_ap, getString(R.string.currency_ap)), Triple("credits", R.drawable.currency_icon_gold, getString(R.string.currency_credits)),
                            Triple("gems", R.drawable.currency_icon_gem, getString(R.string.currency_gems))).map { (key, icon, label) ->
                            val (value, detail) = readings?.get(key) ?: ("—" to getString(R.string.resource_not_scanned, label))
                            ResourceChip(icon, value, detail, onClick = if (key == "ap") ({
                                scope.launch {
                                    val message = withContext(Dispatchers.IO) { apRecoveryTime(profile) } ?: return@launch
                                    apTip = System.nanoTime() to message
                                }
                            }) else null, tip = if (key == "ap") apTip?.second else null)
                        }, roll = resourceRoll[profile.id] == true && !readings.isNullOrEmpty())
                    }
                }
                if (resourceRoll[profile.id] == true && readings != null) LaunchedEffect(Unit) { kotlinx.coroutines.delay(1200); resourceRoll.remove(profile.id) }
            }
        }
    }

    // ---------------------------------------------------------------- 调度

    @Composable
    private fun SchedulePage() {
        val selected = selectedProfile ?: return
        Caption(getString(R.string.schedule_enabled_summary, selected.name, scheduleEnabled, scheduleTotal), Modifier.homeItem()) {
            // "已保存" pops in as a small success pill instead of a text suffix (same timing as before).
            androidx.compose.animation.AnimatedVisibility(scheduleSaved, enter = androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = .5f, stiffness = 700f)) + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.fadeOut()) {
                BText(getString(R.string.status_saved_check), 11f, Ui.Success, Modifier.background(Ui.Success.copy(alpha = .12f), CircleShape), weight = FontWeight.Bold,
                    padding = PaddingValues(horizontal = 9.dp, vertical = 3.dp))
            }
        }
        Row(Modifier.fillMaxWidth().homeItem(), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun compact(label: String, action: () -> Unit) =
                BButton(label, Modifier.weight(1f).homeItem(), flat = true, minHeight = 32.dp, textSize = 11.5f) { safely(action) }
            compact(if (scheduleEnabled == scheduleTotal) getString(R.string.schedule_disable_all) else getString(R.string.schedule_enable_all)) {
                val current = store.events(selected)
                val allEnabled = (0 until current.length()).all { current.getJSONObject(it).getBoolean("enabled") }
                store.setAllEnabled(selected.id, !allEnabled); renderPage()
            }
            compact(getString(R.string.schedule_refresh_now)) { store.resetSchedule(selected.id); renderPage() }
            compact(getString(R.string.schedule_postpone_all)) { store.resetSchedule(selected.id, true); renderPage() }
        }
        Row(Modifier.fillMaxWidth().homeItem(), verticalAlignment = Alignment.CenterVertically) {
            // Filter behavior and saved values are independent of display labels.
            val filters = TaskFilter.entries
            Segments(filters.map { getString(it.labelRes) }, filters.indexOf(taskFilter), Modifier.weight(1f).homeItem()) { safely { taskFilter = filters[it]; renderPage() } }
            SortToggle(sortByTime) { sortByTime = it; renderPage() }
        }
        if (scheduleRows.isEmpty()) BText(getString(R.string.tasks_filter_empty), 14f, Ui.Muted, Modifier.fillMaxWidth().homeItem())
        val draggable = !sortByTime && taskFilter == TaskFilter.ALL
        ScheduleTable(scheduleRows, draggable, scrollOf(HomeTab.SCHEDULE), { viewport }, ::stateColor,
            onConfigure = { event -> safely {
                startActivity(Intent(this, ScheduleActivity::class.java).putExtra("profileId", selected.id).putExtra("task", event.getString("func_name")))
            } },
            onRunNow = { event -> safely {
                store.resetTaskSchedule(selected.id, event.getString("func_name"))
                eventPoll?.cancel()
                buildSchedule(store.events(selected))
                scheduleSaved = true
            } },
            onToggle = { row, enabled ->
                try {
                    val events = store.events(selected)
                    val index = (0 until events.length()).first { events.getJSONObject(it).getString("func_name") == row.name }
                    store.setEnabled(selected.id, index, enabled)
                    row.event.put("enabled", enabled)
                    // The old code set "· 已保存" and then rebuilt the page, so the rebuilt summary has no suffix.
                    renderPage(keepScroll = true)
                } catch (error: Exception) { showError(error); throw error }
            },
            onReorder = { names ->
                try {
                    store.reorder(selected.id, names)
                    val byName = scheduleRows.associateBy { it.name }
                    names.forEachIndexed { i, name -> byName[name]?.event?.put("priority", i + 1) }
                    scheduleRows = names.mapNotNull { byName[it] }
                    scheduleKeyValue = ""
                    val current = store.events(selected)
                    scheduleEnabled = (0 until current.length()).count { current.getJSONObject(it).getBoolean("enabled") }
                    scheduleTotal = current.length(); scheduleSaved = true
                } catch (error: Exception) { showError(error); throw error }
            },
            onDragging = { scheduleDragging = it; if (it) eventPoll?.cancel() },
            modifier = Modifier.homeItem())
    }

    // ---------------------------------------------------------------- 日志

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.LogPage() {
        // Keep the last display cached, but cancel processing while this tab is hidden.
        if (LocalTabSelected.current) logModel.Track(LiveTask.logs, logQuery, logLevel)
        Row(Modifier.fillMaxWidth().homeItem(), verticalAlignment = Alignment.CenterVertically) {
            LogSearch(logQuery, { logQuery = it }, Modifier.weight(1f).homeItem())
            ToggleButton(getString(R.string.log_follow), followLogs, Modifier.padding(end = 6.dp), textSize = 11f, minHeight = 32.dp) { followLogs = !followLogs }
            LogExportButton(Modifier.padding(end = 6.dp).size(32.dp))
            Box(Modifier.size(32.dp).background(Ui.Card, RoundedCornerShape(10.dp)).border(1.dp, Ui.Border, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(8.dp)).clickable {
                    startActivity(Intent(this@HomeActivity, LogActivity::class.java)
                        .putExtra("query", logQuery).putExtra("level", logLevel).putExtra("follow", followLogs))
                }.semantics { contentDescription = getString(R.string.log_fullscreen) }.padding(5.dp), contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.ic_fullscreen), null)
            }
        }
        Row(Modifier.fillMaxWidth().homeItem(), verticalAlignment = Alignment.CenterVertically) {
            LogLevels(logLevel, Modifier.weight(1f).homeItem()) { logLevel = it }
            LogCount(logModel, Modifier.width(80.dp))
        }
        LogOutput(logModel, followLogs, 10.dp, Modifier.fillMaxWidth().weight(1f))
    }

    // ---------------------------------------------------------------- 设置

    @Composable
    private fun SettingsPage() {
        val selected = selectedProfile ?: return
        val panel = settingsPanels[selected.id] ?: return
        panel.Content(Modifier.fillMaxWidth().homeItem())
        if (panel.searching) return
        SettingsCard(getString(R.string.profile_management), Modifier.homeItem()) { safely { startActivity(Intent(this, ProfileActivity::class.java)) } }
        // 外观: follow system / light / dark, applied live with a cross-fade (Appearance.switch).
        BCard(Modifier.homeItem()) {
            Row(Modifier.fillMaxWidth().homeItem(), verticalAlignment = Alignment.CenterVertically) {
                BText(getString(R.string.settings_appearance), 13f, modifier = Modifier.weight(1f).homeItem(), weight = FontWeight.Bold)
                BText(if (Ui.night) getString(R.string.appearance_dark) else getString(R.string.appearance_light), 11f, Ui.Muted)
            }
            var mode by remember { mutableIntStateOf(Appearance.mode(this@HomeActivity)) }
            Segments(listOf(getString(R.string.appearance_system), getString(R.string.appearance_light), getString(R.string.appearance_dark)), mode, Modifier.fillMaxWidth().homeItem(),
                descriptions = listOf(getString(R.string.accessibility_appearance_system), getString(R.string.accessibility_appearance_light), getString(R.string.accessibility_appearance_dark))) { picked ->
                mode = picked; safely { Appearance.switch(this@HomeActivity, picked) }
            }
        }
        BCard(Modifier.homeItem()) {
            val access = shizuku
            val authorized = access == ShizukuAccess.State.READY
            Row(Modifier.fillMaxWidth().homeItem(), verticalAlignment = Alignment.CenterVertically) {
                BText(getString(R.string.settings_app_permissions), 13f, modifier = Modifier.weight(1f).homeItem(), weight = FontWeight.Bold)
                val tone = if (authorized) Ui.Success else Ui.Danger
                Row(Modifier.background(tone.copy(alpha = .12f), CircleShape).padding(horizontal = 9.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(tone, CircleShape)); Spacer(Modifier.width(5.dp))
                    BText(access.label, 11f, tone, weight = FontWeight.Bold, padding = NoPadding)
                }
            }
            BButton(access.action, Modifier.fillMaxWidth().homeItem(), flat = true) { requestShizukuAccess() }
            BButton(getString(R.string.settings_app_battery), Modifier.fillMaxWidth().homeItem(), flat = true) {
                safely { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:$packageName"))) }
            }
        }
        if (BuildConfig.DEBUG) SettingsCard(getString(R.string.settings_developer), Modifier.homeItem()) { safely { startActivity(Intent().setClassName(this, "moe.baas.aio.MainActivity")) } }
        val core by androidx.compose.runtime.produceState<CoreUpdater.Status?>(null) {
            value = withContext(Dispatchers.IO) { runCatching { CoreUpdater.status(this@HomeActivity) }.getOrNull() }
        }
        SettingsCard(getString(R.string.title_update), Modifier.homeItem(), core?.let { CoreUpdateDialog.version(it.commit, it.commitTime) }) { safely { CoreUpdateDialog.show(this) } }
        SettingsCard(getString(R.string.title_about), Modifier.homeItem()) { safely { AboutDialog.show(this) } }
    }

    // ---------------------------------------------------------------- lifecycle

    @Deprecated("Platform activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode in 201..203 && ::secondaryPages.isInitialized) {
            secondaryPages.result(requestCode, resultCode, data)
            return
        }
        if (requestCode != 301) return
        val name = exportingFailureFrame
        exportingFailureFrame = null
        if (resultCode != RESULT_OK) return
        safely {
            val image = FailureFrames.file(this, JSONObject().put("file", name))
            check(image?.isFile == true) { getString(R.string.failure_image_cleaned) }
            contentResolver.openOutputStream(requireNotNull(data?.data), "wt").use { output ->
                requireNotNull(output) { getString(R.string.storage_open_failed) }
                requireNotNull(image).inputStream().use { it.copyTo(output) }
            }
            UiNotice.show(this, getString(R.string.image_saved))
        }
    }

    private fun showError(error: Exception) { UiNotice.show(this, error.message ?: getString(R.string.error_operation_failed), error = true) }
    private fun safely(action: () -> Unit) { try { action() } catch (error: Exception) { showError(error) } }
    override fun onResume() {
        // Finish Android's notification permission before opening Shizuku's dialog.
        if (TaskNotifications.requestPermission(this)) notificationPermissionPending = true
        super.onResume(); visible = true
        if (coreReady && ::secondaryPages.isInitialized) secondaryPages.resume()
        // createContentView already initialized the selected profile and schedule for first display.
        if (!firstResume && coreReady && ::secondaryPages.isInitialized) {
            val available = store.initialize()
            settingsPanels.keys.retainAll(available.map { it.id }.toSet())
            val selected = store.selected(available)
            settingsPanels[selected.id]?.reloadIfClean()
            renderPage(keepScroll = selectedProfile?.id == selected.id, available = available)
        }
        firstResume = false // PreviewActivity.onResume already refreshes the display.
        scheduleHandler.removeCallbacks(pollSchedule); scheduleHandler.postDelayed(pollSchedule, 2000)
    }
    private var notificationPermissionPending = false
    override val autoRequestShizukuPermission get() = !notificationPermissionPending
    @Deprecated("Platform permission result API (requestPermissions 103 from TaskNotifications)")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        @Suppress("DEPRECATION") super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 103) {
            notificationPermissionPending = false
            refreshShizukuAccess()
        }
    }
    override fun onPause() {
        visible = false; eventPoll?.cancel(); scheduleHandler.removeCallbacks(pollSchedule)
        super.onPause()
    }
    override fun onDestroy() {
        if (::secondaryPages.isInitialized) secondaryPages.destroy()
        scheduleHandler.removeCallbacksAndMessages(null)
        TaskRuntime.remove(changed); super.onDestroy()
    }
}
