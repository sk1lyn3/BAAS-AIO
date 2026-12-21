package moe.baas.aio

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [LogFollowTest.TestMagnifier::class])
class LogFollowTest {
    // Robolectric has no surface for the magnifier's PixelCopy during a touch selection.
    @Implements(android.widget.Magnifier::class)
    class TestMagnifier {
        @Implementation fun show(x: Float, y: Float) {}
        @Implementation fun show(x: Float, y: Float, cx: Float, cy: Float) {}
    }

    private class CopyToolbar : TextToolbar {
        override var status = TextToolbarStatus.Hidden
        var selectAll: (() -> Unit)? = null
        var copy: (() -> Unit)? = null
        override fun hide() { status = TextToolbarStatus.Hidden }
        override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?,
                              onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {
            status = TextToolbarStatus.Shown
            selectAll = onSelectAllRequested
            copy = onCopyRequested
        }
    }

    @get:Rule val rule = createComposeRule()

    @Test fun filteredWindowCatchesUpAfterMissingMoreThanOneLiveWindow() {
        TaskLog.attach(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir)
        assertEquals(0, TaskLog.tail("needle", 3).count)
        val trace = "x".repeat(50) + "\n  File activity.py\nNeedle"
        TaskRuntime.appendLog(3, "$trace\r\n")
        TaskRuntime.appendLog(1, "needle")
        repeat(TaskLog.WINDOW) { TaskRuntime.appendLog(1, "poll $it") }
        val caughtUp = TaskLog.tail("needle", 3)
        assertEquals(trace, caughtUp.groups.single().hits.single().message)
        TaskRuntime.appendLog(3, "other")
        TaskRuntime.appendLog(3, "needle again")
        val live = TaskLog.tail("needle", 3)
        assertEquals(listOf(trace, "needle again"), live.groups.single().hits.map { it.message })
        assertEquals(live.groups.single().hits, TaskLog.tail("needle", 3).groups.single().hits)
        assertEquals(TaskLog.WINDOW, TaskLog.recent().size)
    }

    @Test fun unlabelledServiceLinesDoNotInheritThePreviousStickyHeader() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        TaskLog.attach(context.filesDir)
        val gate = TaskGate(context)
        gate.logProfile("/profiles/test", "refresh_resources")
        gate.log(1, "boundary_test scan")
        repeat(60) { TaskRuntime.appendLog(1, "boundary_test service $it") }
        val model = LogModel()
        rule.setContent {
            model.Track("boundary_test", 0)
            LogOutput(model, true, 8.dp, Modifier.size(260.dp, 140.dp))
        }
        rule.waitUntil(5000) { model.groups.size == 2 }
        rule.waitForIdle()
        rule.onNodeWithText("刷新资源").assertDoesNotExist()
    }

    @Test fun followAndSelectAllIncludeOffscreenMessagesAndNewlines() {
        val model = LogModel()
        val follow = mutableStateOf(false)
        val messages = (1..TaskLog.WINDOW).map { if (it < TaskLog.WINDOW) "row $it" else "line\n".repeat(64) + "last line" }
        messages.forEach { TaskRuntime.appendLog(1, it) }
        lateinit var clipboard: ClipboardManager
        val toolbar = CopyToolbar()
        rule.setContent {
            clipboard = LocalClipboardManager.current
            model.Track("", 0)
            CompositionLocalProvider(LocalTextToolbar provides toolbar) {
                LogOutput(model, follow.value, 8.dp, Modifier.size(260.dp, 140.dp))
            }
        }
        rule.waitUntil(5000) { model.groups.lastOrNull()?.blocks?.lastOrNull()?.text?.endsWith("last line") == true }
        val output = rule.onNode(hasScrollAction())
        fun range() = output.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val before = range()
        assertTrue(before.value() < before.maxValue())
        rule.runOnIdle { follow.value = true }
        val after = range()
        assertTrue(after.value() > 0f)
        assertEquals(after.maxValue(), after.value(), 0f)

        output.performTouchInput { longClick(Offset(width * .08f, height * .5f)) }
        rule.runOnIdle { checkNotNull(toolbar.selectAll).invoke() }
        rule.runOnIdle { checkNotNull(toolbar.copy).invoke() }
        assertEquals(messages.joinToString("\n") { "[INFO] $it" }, clipboard.getText()?.text)
    }

    @Test
    @Config(qualifiers = "w440dp-h820dp")
    fun dragPastOffscreenAnchorWhileLiveWindowAdvances() {
        val model = LogModel()
        fun row(i: Int) = "record_${i.toString().padStart(3, '0')} log sample"
        repeat(130) { TaskRuntime.appendLog(1, row(it)) }
        lateinit var clipboard: ClipboardManager
        val toolbar = CopyToolbar()
        rule.setContent {
            clipboard = LocalClipboardManager.current
            model.Track("record_", 0)
            CompositionLocalProvider(LocalTextToolbar provides toolbar) {
                LogOutput(model, false, 0.dp, Modifier.size(320.dp, 512.dp))
            }
        }
        rule.waitUntil(5000) { model.groups.lastOrNull()?.blocks?.lastOrNull()?.text?.endsWith(row(129)) == true }
        rule.waitForIdle()
        val list = rule.onNode(hasScrollAction())
        val viewport = list.fetchSemanticsNode().size.height
        val end = rule.onNode(SemanticsMatcher("end handle") { node ->
            node.config.any { it.key.name == "SelectionHandleInfo" && "SelectionEnd" in it.value.toString() }
        }, useUnmergedTree = true)
        list.performTouchInput { longClick(Offset(width * .33f, height * .085f)) }
        end.performTouchInput { swipe(center, center + Offset(0f, viewport * .70f), 400) }
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, viewport * .57f) }
        rule.waitForIdle()
        repeat(TaskLog.WINDOW + 1) { TaskRuntime.appendLog(1, "record_updated_$it") }
        rule.mainClock.advanceTimeBy(350)
        end.performTouchInput { swipe(center, center + Offset(0f, viewport * .52f), 400) }
        rule.runOnIdle { checkNotNull(toolbar.copy).invoke() }
        rule.waitForIdle()
        val expected = (4..29).joinToString("\n") { "[INFO] ${row(it)}" }
        assertTrue(expected in clipboard.getText()!!.text)
        rule.mainClock.advanceTimeBy(550)
        rule.waitUntil(5000) { model.groups.last().blocks.last().text.endsWith("record_updated_${TaskLog.WINDOW}") }
        list.performTouchInput { longClick(Offset(width * .33f, height * .2f)) }
        list.performTouchInput { click() }
        rule.runOnIdle { assertTrue(!model.selecting) }
    }

    @Test fun titleCopiesOnlyThisRunIncludingHiddenLines() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        TaskLog.attach(context.filesDir)
        val section = LogSection("学校", "日服", "lesson", "课程表", 1)
        TaskLog.append(1, "other run", section)
        val current = section.copy(timeMs = 2)
        TaskLog.append(1, "before", current)
        TaskLog.append(3, "select_title_match\ntrace", current)
        TaskLog.append(1, "after", current)
        val model = LogModel()
        lateinit var clipboard: ClipboardManager
        rule.setContent {
            clipboard = LocalClipboardManager.current
            model.Track("select_title_match", 3)
            LogOutput(model, false, 0.dp, Modifier.size(300.dp, 260.dp))
        }
        rule.waitUntil(5000) { model.groups.singleOrNull()?.source?.section == current }
        rule.onNodeWithContentDescription(context.getString(R.string.log_copy_task)).performTouchInput { click() }
        assertEquals("[INFO] before\n[ERROR] select_title_match\ntrace\n[INFO] after", clipboard.getText()?.text)
        rule.onNodeWithText("before", substring = true).assertDoesNotExist()
    }

    @Test fun draggingAcrossATitleStopsAtTheTaskBoundary() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        TaskLog.attach(context.filesDir)
        val first = LogSection("学校", "日服", "lesson", "课程表", 1)
        repeat(4) { TaskLog.append(1, "task_edge_first_$it", first) }
        repeat(6) { TaskLog.append(1, "task_edge_second_$it", first.copy(timeMs = 2)) }
        val model = LogModel()
        val toolbar = CopyToolbar()
        lateinit var clipboard: ClipboardManager
        rule.setContent {
            clipboard = LocalClipboardManager.current
            model.Track("task_edge_", 0)
            CompositionLocalProvider(LocalTextToolbar provides toolbar) {
                LogOutput(model, false, 0.dp, Modifier.size(300.dp, 320.dp))
            }
        }
        rule.waitUntil(5000) { model.groups.size == 2 }
        rule.onNodeWithText("task_edge_first_0", substring = true).performTouchInput { longClick(Offset(width * .22f, height * .1f)) }
        val end = rule.onNode(SemanticsMatcher("end handle") { node ->
            node.config.any { it.key.name == "SelectionHandleInfo" && "SelectionEnd" in it.value.toString() }
        }, useUnmergedTree = true)
        end.performTouchInput { swipe(center, center + Offset(0f, 170.dp.toPx()), 300) }
        rule.runOnIdle { checkNotNull(toolbar.copy).invoke() }
        assertTrue(clipboard.getText()!!.text.endsWith("task_edge_first_3"))
        rule.runOnIdle { assertTrue(!model.selecting) }
    }

}
