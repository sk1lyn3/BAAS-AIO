package moe.baas.aio

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.flowWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** LogFilters search box: magnifier, 11sp input, clear button. */
@Composable
fun LogSearch(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier, compact: Boolean = true) {
    val context = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Row(modifier.field(focused), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp, 32.dp), contentAlignment = Alignment.Center) { Image(painterResource(R.drawable.ic_search), null) }
        BInput(query, onQuery, Modifier.weight(1f).height(32.dp).onFocusChanged { focused = it.isFocused }, hint = context.getString(if (compact) R.string.log_search_short else R.string.log_search), size = 11f, framed = false,
            keyboard = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { keyboard?.hide(); focus.clearFocus() }))
        if (query.isNotEmpty()) Ui.Quiet {
            Box(Modifier.size(24.dp, 32.dp).clickable { onQuery("") }.semantics { contentDescription = context.getString(R.string.log_clear_search) }, contentAlignment = Alignment.Center) {
                BText("×", 18f, Ui.Muted, padding = NoPadding)
            }
        }
    }
}

private val levelColors = listOf(Ui.Blue, Color(0xFF2563EB), Color(0xFFB45309), Color(0xFFDC2626), Color(0xFF9333EA))
private val levelNames = listOf(R.string.log_level_all, R.string.log_level_info, R.string.log_level_warning, R.string.log_level_error, R.string.log_level_critical)

@Composable
fun LogLevels(level: Int, modifier: Modifier = Modifier, change: (Int) -> Unit) =
    Segments(listOf(stringResource(R.string.filter_all), "INFO", "WARN", "ERROR", "CRIT"), level, modifier, textSize = 10f, height = 32.dp,
        colors = levelColors, descriptions = levelNames.map { stringResource(it) }, change = change)

private val logColors = listOf(Ui.Muted, Color(0xFF60A5FA), Color(0xFFF59E0B), Color(0xFFF87171), Color(0xFFC084FC))
private val mark = SpanStyle(color = Color(0xFFFDE68A), background = Color(0x554D3F20))

private fun AnnotatedString.Builder.highlight(text: String, terms: List<String>) {
    val base = length
    append(text)
    for (term in terms) {
        var at = text.indexOf(term, ignoreCase = true)
        while (at >= 0) {
            addStyle(mark, base + at, base + at + term.length)
            at = text.indexOf(term, at + term.length, ignoreCase = true)
        }
    }
}

/** Observe the log only while the view is on screen. */
internal class LogModel {
    data class Block(val id: Int, val text: AnnotatedString, val accent: Int?)
    class Group(val source: LogHistory.Group?, val blocks: List<Block>)
    var groups by mutableStateOf<List<Group>>(emptyList())
        private set
    var count by mutableStateOf("")
        private set
    var terms by mutableStateOf<List<String>>(emptyList())
        private set
    private var expanded by mutableStateOf(emptySet<LogSection>())
    var selecting by mutableStateOf(false)

    fun toggle(header: LogSection) {
        expanded = if (header in expanded) expanded - header else expanded + header
    }

    @Composable
    fun Track(query: String, level: Int) {
        val context = LocalContext.current.applicationContext
        val filter = query.trim() to level
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val focus = LocalFocusManager.current
        LaunchedEffect(filter) {
            if (selecting) focus.clearFocus()
            expanded = emptySet()
        }
        // Hold the displayed window while selecting. The journal keeps recording new lines.
        LaunchedEffect(lifecycle, filter, selecting) {
            if (selecting) return@LaunchedEffect
            TaskLog.attach(context.filesDir)
            var lastRenderAt = 0L
            val (search, severity) = filter
            val filtered = search.isNotEmpty() || severity != 0
            val words = logTerms(search)
            val emptyText = context.getString(if (filtered) R.string.log_no_matches else R.string.log_empty)
            snapshotFlow { expanded }.combine(TaskLog.updates) { open, _ -> open }
                .flowWithLifecycle(lifecycle).conflate().collect { open ->
                    delay(maxOf(0L, 200L - (SystemClock.uptimeMillis() - lastRenderAt)))
                    val loaded = withContext(Dispatchers.IO) { TaskLog.tail(search, severity, open, context) }
                    val previous = if (terms == words) groups else emptyList()
                    val result = withContext(Dispatchers.Default) { render(loaded, words, emptyText, previous) }
                    terms = words
                    val label = when {
                        !filtered -> R.string.log_window_count
                        loaded.count == TaskLog.WINDOW -> R.string.log_match_limit
                        else -> R.string.log_match_count
                    }
                    count = context.getString(label, loaded.count)
                    groups = result
                    lastRenderAt = SystemClock.uptimeMillis()
                }
        }
        DisposableEffect(Unit) {
            onDispose {
                if (selecting) focus.clearFocus()
                TaskLog.releaseHistory()
            }
        }
    }

    private fun render(window: TaskLog.Window, terms: List<String>, emptyText: String, previous: List<Group>): List<Group> {
        if (window.groups.isEmpty()) return listOf(Group(null, listOf(Block(0, AnnotatedString(emptyText), null))))
        val cached = previous.associateBy { it.source?.id }
        return window.groups.map { group ->
            val old = cached[group.id]
            if (old?.source == group) return@map old
            val rows = group.expanded ?: group.hits
            val matches = group.expanded?.let { group.hits.toHashSet() }
            fun accent(row: LogHistory.Row) = row.level.takeIf { matches != null && row in matches }
            val blocks = mutableListOf<Block>()
            var start = 0
            var text = AnnotatedString.Builder()
            rows.forEachIndexed { i, row ->
                val level = row.level
                val focus = accent(row)
                val dim = matches != null && focus == null
                val color = logColors[level]
                text.withStyle(SpanStyle(color = if (dim) color.copy(alpha = .65f) else color)) {
                    highlight("[${logLevels[level]}] ", terms)
                }
                if (dim) text.withStyle(SpanStyle(color = Color(0xFF94A3B8))) { append(row.message) }
                else text.highlight(row.message, terms)
                if (i < rows.lastIndex) text.append('\n')
                // Stable boundaries keep the middle blocks laid out as the live window moves.
                if (i == rows.lastIndex || row.id % 60 == 0 || text.length >= 4000 || accent(rows[i + 1]) != focus) {
                    blocks.add(Block(rows[start].id, text.toAnnotatedString(), focus))
                    start = i + 1
                    text = AnnotatedString.Builder()
                }
            }
            Group(group, blocks)
        }
    }
}

@Composable
internal fun LogCount(model: LogModel, modifier: Modifier = Modifier) =
    BText(model.count, 10f, Ui.Muted, modifier, align = TextAlign.End)

@Composable
fun LogExportButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current as? android.app.Activity ?: return
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.log_export)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-ndjson")) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    TaskLog.attach(context.filesDir)
                    context.contentResolver.openOutputStream(uri, "wt").use { TaskLog.exportTo(requireNotNull(it)) }
                }
                UiNotice.show(context, context.getString(R.string.log_exported))
            } catch (error: Exception) {
                UiNotice.show(context, error.message ?: context.getString(R.string.error_operation_failed), error = true)
            }
        }
    }
    Box(modifier.background(Ui.Card, RoundedCornerShape(10.dp)).border(1.dp, Ui.Border, RoundedCornerShape(10.dp))
        .clip(RoundedCornerShape(8.dp)).clickable {
            launcher.launch("BAAS-logs-${java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.jsonl")
        }.semantics { contentDescription = label }.padding(5.dp), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.ic_download), null, colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Ui.Blue))
    }
}

private var lastCopiedSection by mutableStateOf<LogSection?>(null)

@Composable
private fun LogDivider(group: LogHistory.Group, terms: List<String>, modifier: Modifier, onToggle: () -> Unit) {
    val header = requireNotNull(group.section)
    val open = group.open
    val focus = LocalFocusManager.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val tint = if (BuildConfig.DEBUG) Color(0xFFF7B4D2) else Color(0xFF7DD3FC)
    val fill = if (BuildConfig.DEBUG) { if (Ui.night) 0xFF241E32 else 0xFF2B263C }
        else if (Ui.night) 0xFF112338 else 0xFF172C43
    val action = stringResource(if (open) R.string.log_collapse else R.string.log_expand)
    val shape = RoundedCornerShape(7.dp)
    Row(modifier.fillMaxWidth().height(30.dp).clip(shape).background(Color(fill))
        .then(if (group.expandable) Modifier.clickable(onClickLabel = action, onClick = onToggle) else Modifier)
        .padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(3.dp, 13.dp).background(Ui.primaryBrush, RoundedCornerShape(2.dp)))
        Row(Modifier.weight(1f).padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (header.profile.isNotEmpty()) {
                Text(buildAnnotatedString { highlight(header.profile, terms) }, Modifier.widthIn(max = 100.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = textStyle(12f, tint, FontWeight.Bold))
                Text(" · ", style = textStyle(12f, Color(0xFF879BB3)))
            }
            Text(buildAnnotatedString { highlight(header.title, terms) }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = textStyle(12f, Color(0xFFE2E8F0), FontWeight.Bold))
        }
        Text(buildAnnotatedString { highlight(header.clock, terms) }, maxLines = 1,
            style = textStyle(11f, Color(0xFFA8B9CD), family = FontFamily.Monospace))
        if (group.expandable) {
            val angle by animateFloatAsState(if (open) 270f else 90f, label = "logContext")
            Image(painterResource(R.drawable.ic_chevron), null, Modifier.padding(start = 6.dp).size(15.dp).rotate(angle),
                colorFilter = ColorFilter.tint(tint))
        }
        Box(Modifier.size(32.dp, 30.dp).clickable {
            focus.clearFocus()
            clipboard.setText(AnnotatedString(group.copyText()))
            lastCopiedSection = header
            Toast.makeText(context, R.string.status_copied, Toast.LENGTH_SHORT).show()
        }, contentAlignment = Alignment.Center) {
            Image(UiIcons.Copy, stringResource(R.string.log_copy_task), Modifier.size(15.dp),
                alpha = if (lastCopiedSection == header) .6f else 1f, colorFilter = ColorFilter.tint(tint))
        }
    }
}

// Compose dismisses the selection after copying but keeps focus, which would pause live updates.
private class LogToolbar(private val base: TextToolbar, private val finish: () -> Unit) : TextToolbar by base {
    override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?,
                          onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {
        base.showMenu(rect, onCopyRequested?.let { copy -> { copy(); finish() } },
            onPasteRequested, onCutRequested, onSelectAllRequested)
    }
}

@Composable
private fun LogBlock(block: LogModel.Block, overlap: Dp, style: TextStyle, modifier: Modifier) {
    val accent = block.accent
    val decoration = if (accent == null) Modifier else Modifier.drawBehind {
        drawRoundRect(Color(0xFF1E293B), cornerRadius = CornerRadius(3.dp.toPx()))
        drawRoundRect(logColors[accent], size = Size(2.dp.toPx(), size.height), cornerRadius = CornerRadius(1.dp.toPx()))
    }
    val trim = if (!block.text.endsWith('\n')) Modifier else Modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        layout(child.width, child.height - overlap.roundToPx()) { child.place(0, 0) }
    }
    Text(block.text, modifier.fillMaxWidth().then(decoration).then(trim).padding(horizontal = 5.dp), style = style)
}

private class LogAnchor(val section: LogSection, val y: Int) {
    var hitY: Int? = null
}

// All text in a selection shares one lifetime, including offscreen blocks.
@Composable
private fun LogBody(group: LogModel.Group, overlap: Dp, style: TextStyle, anchor: LogAnchor?) {
    val hit = if (anchor == null) -1 else group.blocks.indexOfFirst { it.accent != null }
    SelectionContainer {
        Column {
            group.blocks.forEachIndexed { i, block ->
                key(block.id) {
                    val marker = if (i == hit && i > 0) Modifier.onPlaced {
                        anchor?.hitY = it.positionInParent().y.roundToInt()
                    } else Modifier
                    LogBlock(block, overlap, style, marker)
                }
            }
        }
    }
}

// Focusing a partly visible task on long press must not move the line under the finger.
@OptIn(ExperimentalFoundationApi::class)
private object LogFocusScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
        if (offset < containerSize && offset + size > 0) 0f
        else super.calculateScrollDistance(offset, size, containerSize)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LogOutput(model: LogModel, follows: Boolean, padding: Dp, modifier: Modifier = Modifier,
                       pause: () -> Unit = {}) {
    val focus = LocalFocusManager.current
    val groups = model.groups
    val end = groups.size * 2
    val scroll = rememberLazyListState(if (follows) end else 0)
    val stopFollowing by rememberUpdatedState(pause)
    var anchor by remember { mutableStateOf<LogAnchor?>(null) }
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) stopFollowing() }
    }
    LaunchedEffect(groups, follows) {
        if (follows && end > 0) scroll.scrollToItem(end)
    }
    LaunchedEffect(groups) {
        val target = anchor ?: return@LaunchedEffect
        val index = groups.indexOfFirst { it.source?.section == target.section }
        if (index >= 0) {
            scroll.scrollToItem(index * 2, -target.y)
            target.hitY?.let { scroll.scrollToItem(index * 2 + 1, it - scroll.layoutInfo.viewportSize.height / 3) }
        }
        anchor = null
    }
    val background = Color(if (Ui.night) 0xFF060C17 else 0xFF0F172A)
    val toolbar = LocalTextToolbar.current
    val copy = remember(toolbar, focus) { LogToolbar(toolbar) { focus.clearFocus() } }
    Box(modifier.softShadow(6.dp, RoundedCornerShape(16.dp), 0.18f).background(background, RoundedCornerShape(16.dp))
        .border(1.dp, Ui.Border.copy(alpha = if (Ui.night) 1f else 0f), RoundedCornerShape(16.dp)).padding(padding)) {
        if (groups.isEmpty()) {
            if (LocalTabSelected.current) CircularProgressIndicator(Modifier.align(Alignment.Center).size(22.dp), color = Ui.Blue, strokeWidth = 2.dp)
            return@Box
        }
        val style = remember { textStyle(12f, Color(0xFFCBD5E1), family = FontFamily.Monospace).copy(lineHeight = 19.2.sp) }
        // Preserve the newline for copying. Its trailing blank line uses font metrics.
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val density = LocalDensity.current
        val overlap = remember(measurer, density) {
            val sample = measurer.measure("x\nx\n", style)
            val advance = sample.getLineBaseline(1) - sample.getLineBaseline(0)
            with(density) { (sample.size.height - 2 * advance).toDp() }
        }
        CompositionLocalProvider(LocalTextToolbar provides copy, LocalBringIntoViewSpec provides LogFocusScroll) {
            LazyColumn(Modifier.fillMaxSize().onFocusChanged { model.selecting = it.hasFocus }.focusGroup()
                .pointerInput(model.selecting) {
                    if (model.selecting) awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        if (waitForUpOrCancellation() != null) focus.clearFocus()
                    }
                }, state = scroll) {
                for (group in groups) {
                    val source = group.source
                    val id = source?.id ?: 0
                    val headerKey = -id - 1
                    stickyHeader(key = headerKey) {
                        val header = source?.section
                        // End the previous sticky title before unlabelled legacy or service logs.
                        if (header == null) Spacer(Modifier.height(1.dp))
                        else LogDivider(source, model.terms, Modifier.background(background).padding(vertical = 4.dp)) {
                            val y = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == headerKey }?.offset ?: 0
                            anchor = LogAnchor(header, y.coerceAtLeast(0))
                            focus.clearFocus()
                            stopFollowing()
                            model.toggle(header)
                        }
                    }
                    item(key = id) {
                        LogBody(group, overlap, style, anchor?.takeIf { it.section == source?.section && source.open })
                    }
                }
                item { Spacer(Modifier.height(1.dp)) }
            }
        }
    }
}
