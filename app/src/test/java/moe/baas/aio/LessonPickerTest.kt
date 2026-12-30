package moe.baas.aio

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-port-xxhdpi")
class LessonPickerTest {
    @get:Rule val rule = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun shortListsAndExplicitEmptyRewardsRoundTrip() {
        val catalog = ConfigCatalog(context)
        val draft = JSONObject(catalog.defaults.toString()).put("server", "国际服")
            .put(LessonPlan.TIMES, JSONArray("[1,0,2]"))
            .put(LessonPlan.REWARDS, JSONArray("[[],[\"normal\"]]"))
        val plan = LessonPlan(catalog, draft)
        assertTrue(plan.changes().isEmpty())
        assertEquals("[1,0,2]", plan.times().toString())
        assertTrue(plan.rewards[0].isEmpty())
        assertEquals(LessonPlan.tiers.toSet(), plan.rewards.last())
        plan.setCount(11, "1")
        plan.rewards[11] = setOf("superior")
        val changes = plan.changes()
        changes.forEach { (key, value) -> catalog.validate(key, value) }
        assertEquals("[1,0,2,0,0,0,0,0,0,0,0,1]", changes[LessonPlan.TIMES].toString())
        val rewards = changes[LessonPlan.REWARDS] as JSONArray
        assertEquals("[]", rewards.getJSONArray(0).toString())
        assertEquals("[\"normal\"]", rewards.getJSONArray(1).toString())
        assertEquals(4, rewards.getJSONArray(10).length())
        assertEquals("[\"superior\"]", rewards.getJSONArray(11).toString())
        assertEquals(2, draft.getJSONArray(LessonPlan.REWARDS).length())
    }

    @Test fun addingLastRegionFirstKeepsCountsAndRewardsOnTheirRegions() {
        val catalog = ConfigCatalog(context)
        val draft = JSONObject(catalog.defaults.toString()).put("server", "日服")
            .put(LessonPlan.TIMES, JSONArray())
        val plan = LessonPlan(catalog, draft)
        val last = plan.names.lastIndex
        plan.setCount(last, "3")
        plan.rewards[last] = setOf("superior")
        plan.setCount(0, "7")
        plan.changes().forEach { (key, value) -> catalog.validate(key, value); draft.put(key, value) }
        val saved = LessonPlan(catalog, draft)
        assertEquals(listOf(last, 0), saved.selected)
        assertEquals("3", saved.counts[last])
        assertEquals("7", saved.counts.first())
        assertEquals(setOf("superior"), saved.rewards[last])
        assertTrue(saved.changes().isEmpty())
        saved.setCount(last, "0")
        saved.setCount(last, "3")
        assertEquals(listOf(0, last), saved.selected)
        assertEquals("[]", saved.changes()[LessonPlan.ORDER].toString())
    }

    @Test fun coreWithoutOrderKeepsCatalogOrder() {
        val catalog = ConfigCatalog(context)
        catalog.defaults.remove(LessonPlan.ORDER)
        val draft = JSONObject(catalog.defaults.toString()).put("server", "日服")
            .put(LessonPlan.TIMES, JSONArray()).put(LessonPlan.ORDER, JSONArray("[12,1]"))
        val plan = LessonPlan(catalog, draft)
        plan.setCount(11, "2")
        plan.setCount(0, "1")
        assertEquals(listOf(0, 11), plan.selected)
        assertFalse(plan.changes().containsKey(LessonPlan.ORDER))
    }

    @Test fun addingClearingAndRemovingKeepRewardChoicesInTheDraft() {
        val catalog = ConfigCatalog(context)
        val draft = JSONObject(catalog.defaults.toString()).put("server", "日服")
            .put(LessonPlan.AFFECTION, false).put(LessonPlan.TIMES, JSONArray("[1,2]"))
            .put(LessonPlan.REWARDS, JSONArray("[[\"advanced\"]]"))
        val plan = LessonPlan(catalog, draft)
        val name = plan.names.first()
        rule.setContent { Ui.Ripples { LessonPicker(plan, {}, {}, {}) } }
        rule.onNodeWithText("清空").performClick()
        rule.onNodeWithText("0 区 · 0 次").assertExists()
        rule.onNodeWithContentDescription("$name 高级").assertDoesNotExist()
        rule.onNodeWithText(name).performClick()
        rule.onNodeWithText("1 区 · 1 次").assertExists()
        rule.onNodeWithContentDescription("$name 高级").assertIsOn()
        rule.onNodeWithContentDescription("$name 特级").assertIsOff().performClick()
        rule.onNodeWithContentDescription("减少${name}上课次数").performClick()
        rule.onNodeWithText(name).performClick()
        rule.onNodeWithContentDescription("$name 特级").assertIsOn()
        rule.runOnIdle {
            assertEquals("[1,0]", plan.times().toString())
            assertEquals("[1,2]", draft.getJSONArray(LessonPlan.TIMES).toString())
        }
    }

    @Test fun cancelLeavesNoChangesAndConfirmSavesCountsAndTiersTogether() {
        val store = ProfileStore(context)
        val profile = store.newProfile("JP", "日服")
        val form = ConfigForm(context, profile.id)
        val fields = form.catalog.fields().filter { it.getString("key") in setOf(LessonPlan.TIMES, LessonPlan.AFFECTION) }
        val name = form.catalog.static.getJSONObject("lesson_region_name").getJSONArray("CN").getString(0)
        rule.setContent { Ui.Ripples { Column { form.Fields(fields, emptyMap()) } } }
        rule.onNodeWithText("各区域上课次数").performClick()
        rule.onNodeWithContentDescription("增加${name}上课次数").performClick()
        rule.onNodeWithText("好感人数优先").assertDoesNotExist()
        rule.onNodeWithText("取消").performClick()
        rule.runOnIdle { assertFalse(form.dirty) }
        rule.onNodeWithText("优先最多学生").performClick()
        rule.onNodeWithText("各区域上课次数").performClick()
        rule.onNodeWithContentDescription("$name 初级").assertDoesNotExist()
        rule.onNodeWithText("取消").performClick()
        rule.onNodeWithText("优先最多学生").performClick()
        rule.onNodeWithText("各区域上课次数").performClick()
        rule.onNodeWithContentDescription("${name}上课次数").performTextReplacement("100")
        rule.onNodeWithText("确定").assertIsNotEnabled()
        rule.onNodeWithContentDescription("${name}上课次数").performTextReplacement("2")
        rule.onNodeWithContentDescription("$name 初级").assertIsOn().performClick()
        rule.onNodeWithContentDescription("$name 初级").assertIsOff()
        rule.onNodeWithText("确定").performClick()
        rule.runOnIdle {
            assertEquals(2, form.changeCount)
            assertEquals(1, store.config(profile.id).values.getJSONArray(LessonPlan.TIMES).getInt(0))
            form.save()
            val saved = store.config(profile.id).values
            assertEquals(2, saved.getJSONArray(LessonPlan.TIMES).getInt(0))
            assertEquals("[\"normal\",\"advanced\",\"superior\"]", saved.getJSONArray(LessonPlan.REWARDS).getJSONArray(0).toString())
        }
    }
}
