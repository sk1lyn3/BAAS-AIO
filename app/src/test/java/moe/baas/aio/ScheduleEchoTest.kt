package moe.baas.aio

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Regression: schedule edit buttons that change the draft JSON (立即, reset times, …) must echo immediately. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleEchoTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun open(taskName: String? = null): ActivityScenario<ScheduleActivity> {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = ProfileStore(ctx); val sel = store.selected()
        val events = store.events(sel)
        // Pick a task whose next run time is "立即" (tick <= 0) so the label must change.
        val task = taskName ?: (0 until events.length()).map { events.getJSONObject(it) }.first { it.optDouble("next_tick", 0.0) <= 0 }.getString("func_name")
        return ActivityScenario.launch(Intent(ctx, ScheduleActivity::class.java).putExtra("profileId", sel.id).putExtra("task", task))
    }

    @Test fun savedWholeNumberIntervalDoesNotPromptOnBack() {
        open("cafe_reward").use { scenario ->
            rule.onNodeWithText("执行时间").performClick()
            rule.onNodeWithText("每小时").performClick()
            rule.onNodeWithText("保存").performClick()
            rule.waitForIdle()
            scenario.onActivity { activity ->
                activity.onBackPressed()
                assertTrue("Saved schedule should close without a discard prompt", activity.isFinishing)
            }
        }
    }

    @Test fun unsavedIntervalStillPromptsOnBack() {
        open("cafe_reward").use { scenario ->
            rule.onNodeWithText("执行时间").performClick()
            rule.onNodeWithText("每半小时").performClick()
            rule.waitForIdle()
            scenario.onActivity { activity ->
                activity.onBackPressed()
                assertFalse(activity.isFinishing)
                assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing)
            }
        }
    }

    @Test fun nowButtonEchoesNextRunTime() {
        open().use {
            rule.onAllNodesWithText("立即").assertCountEquals(2)
            rule.onAllNodesWithText("立即")[1].performClick()
            rule.waitForIdle()
            val now = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).apply { timeZone = TimeZone.getTimeZone("GMT+08:00") }.format(Date())
            rule.onNodeWithText(now).assertExists()
            rule.onAllNodesWithText("立即").assertCountEquals(1)
        }
    }

    @Test fun deleteResetTimeEchoes() {
        open().use {
            // The reset row starts below the fold on smaller test screens.
            val buttons = rule.onAllNodesWithText("删除")
            val before = buttons.fetchSemanticsNodes().size
            buttons[0].performScrollTo().performClick()
            rule.waitForIdle()
            buttons.assertCountEquals(before - 1)
        }
    }
}
