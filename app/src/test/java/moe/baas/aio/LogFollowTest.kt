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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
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

    @get:Rule val rule = createComposeRule()

    @Test fun filteredWindowCatchesUpAfterMissingMoreThanOneLiveWindow() {
        TaskLog.attach(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir)
        val before = TaskLog.tail("needle", 3)
        val trace = "x".repeat(50) + "\n  File activity.py\nNeedle"
        TaskRuntime.appendLog(3, "$trace\r\n")
        TaskRuntime.appendLog(1, "needle")
        repeat(TaskLog.WINDOW) { TaskRuntime.appendLog(1, "poll $it") }
        val caughtUp = TaskLog.tail("needle", 3, before)
        assertEquals(trace, caughtUp.entries.single().getString("message"))
        TaskRuntime.appendLog(3, "other")
        TaskRuntime.appendLog(3, "needle again")
        val live = TaskLog.tail("needle", 3, caughtUp)
        assertEquals(listOf(trace, "needle again"), live.entries.map { it.getString("message") })
        assertEquals(live, TaskLog.tail("needle", 3, live))
        assertEquals(TaskLog.WINDOW, TaskLog.recent().size)
    }

    @Test fun followAndSelectAllIncludeOffscreenMessagesAndNewlines() {
        val model = LogModel()
        val follow = mutableStateOf(false)
        val messages = (1..TaskLog.WINDOW).map { if (it < TaskLog.WINDOW) "row $it" else "line\n".repeat(64) + "last line" }
        messages.forEach { TaskRuntime.appendLog(1, it) }
        lateinit var clipboard: ClipboardManager
        val toolbar = object : TextToolbar {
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
        rule.setContent {
            clipboard = LocalClipboardManager.current
            model.Track("", 0)
            CompositionLocalProvider(LocalTextToolbar provides toolbar) {
                LogOutput(model, follow.value, 8.dp, Modifier.size(260.dp, 140.dp))
            }
        }
        rule.waitUntil(5000) { model.blocks.lastOrNull()?.text?.endsWith("last line") == true }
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
}
