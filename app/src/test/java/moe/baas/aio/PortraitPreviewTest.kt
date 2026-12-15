package moe.baas.aio

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-port-xxhdpi")
class PortraitPreviewTest {
    @get:Rule val rule = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("fold-test", Context.MODE_PRIVATE)
    private val handle get() = rule.onNodeWithTag("preview-handle")
    private val panel get() = rule.onNodeWithTag("portrait-preview")
    private fun height() = panel.getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }

    @Test fun foldKeepsBufferSizeAndBlocksGameTapsUntilExpanded() {
        var touches = 0
        val host = FrameLayout(context).apply {
            setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) touches++; true }
        }
        rule.setContent { PortraitPreview(host, true, ShizukuAccess.State.READY, prefs, {}) { BText("课程表") } }
        val expanded = height()
        val original = host.width to host.height
        assertTrue(original.first > 0 && original.second > 0)
        panel.performTouchInput { click() }
        assertEquals(1, touches)
        handle.performClick()
        rule.onNodeWithText("课程表").assertIsDisplayed()
        assertEquals(expanded / 3, height(), 1f)
        assertEquals(original, host.width to host.height)
        panel.performTouchInput { click(Offset(width * .12f, height * .5f)) }
        assertEquals(expanded, height(), 1f)
        assertEquals(1, touches)
        panel.performTouchInput { click() }
        assertEquals(2, touches)
    }

    @Test fun aTapAnimatesTheViewportWithoutResizingTheSurfaceHost() {
        val sizes = mutableSetOf<Pair<Int, Int>>()
        val host = FrameLayout(context).apply {
            addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ -> sizes += r - l to b - t }
        }
        rule.setContent { PortraitPreview(host, true, ShizukuAccess.State.READY, prefs, {}) { BText("手动操作中") } }
        val expanded = height()
        rule.mainClock.autoAdvance = false
        handle.performClick()
        val steps = List(18) {
            rule.mainClock.advanceTimeBy(32)
            height()
        }
        rule.mainClock.autoAdvance = true
        assertTrue(steps.distinct().size > 4)
        assertTrue(steps.zipWithNext().all { (a, b) -> b <= a })
        assertEquals(expanded / 3, steps.last(), 1f)
        assertEquals(setOf(host.width to host.height), sizes)
    }

    @Test fun shortDragSpringsBackAndTheStripCannotActivateShizuku() {
        var requests = 0
        val host = FrameLayout(context)
        rule.setContent { PortraitPreview(host, false, ShizukuAccess.State.STOPPED, prefs, { requests++ }) {
            BText("未连接")
        } }
        val original = height()
        handle.performTouchInput { swipe(center, center - Offset(0f, 90f), 650) }
        assertEquals(original, height(), 1f)
        handle.performClick()
        assertEquals(original / 3, height(), 1f)
        panel.performTouchInput { click() }
        assertEquals(0, requests)
        assertEquals(original, height(), 1f)
        panel.performTouchInput { click() }
        assertEquals(1, requests)
    }

    @Test fun longNextTaskEllipsizesWithoutTruncatingTheTime() {
        val name = context.getString(R.string.preview_next_task, "特别委托与活动关卡扫荡".repeat(4))
        val time = "12-16 23:55"
        val host = FrameLayout(context)
        rule.setContent {
            PortraitPreview(host, true, ShizukuAccess.State.READY, prefs, {}) {
                PreviewSummary("等待下次任务", name, Ui.PreviewAccent, time)
            }
        }
        handle.performClick()
        fun layout(text: String): TextLayoutResult {
            val result = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(text).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
            return result.single()
        }
        val label = layout(name)
        assertEquals(1, label.lineCount)
        assertTrue(label.isLineEllipsized(0))
        assertFalse(layout(time).isLineEllipsized(0))
    }

    @Test fun dragAndReenterPortraitRestoreTheLastSettledPosition() {
        val host = FrameLayout(context)
        var portrait by mutableStateOf(true)
        rule.setContent {
            if (portrait) PortraitPreview(host, false, ShizukuAccess.State.READY, prefs, {}) { BText("下一配置 · JP") }
        }
        val original = height()
        // A slow drag past halfway must settle at the near end even without fling velocity.
        handle.performTouchInput { swipe(center, center - Offset(0f, 260f), 800) }
        assertEquals(original / 3, height(), 1f)
        rule.runOnIdle { portrait = false }
        handle.assertDoesNotExist()
        rule.runOnIdle { portrait = true }
        assertEquals(original / 3, height(), 1f)
        panel.performTouchInput { swipe(center, center + Offset(0f, 320f), 400) }
        assertEquals(original, height(), 1f)
        rule.onNodeWithText("游戏未启动").assertIsDisplayed()
    }
}
