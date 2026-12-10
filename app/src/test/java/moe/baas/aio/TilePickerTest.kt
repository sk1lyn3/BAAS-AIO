package moe.baas.aio

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TilePickerTest {
    private fun View.children(): List<View> = listOf(this) +
        if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).children() } else emptyList()
    private fun View.button(label: String) = children().filterIsInstance<TextView>().single { it.text == label }
    private fun View.tile(label: String) = children().filterIsInstance<ViewGroup>().single { it.contentDescription == label }
    private val items = listOf(
        TileItem("优香", "1-1 / 4-3", searchText = "Yuuka ユウカ"),
        TileItem("伊织", "14-3 / 20-3", image = ColorDrawable(Color.RED), searchText = "Iori"),
        TileItem("未开放", enabled = false),
    )

    @Test fun filteringKeepsOriginalIndicesAndHiddenSelections() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        var changes = 0
        val handle = TilePicker.build(context, items, booleanArrayOf(true, false, false),
            TilePicker.Options(searchHint = "搜索")) { changes++ }
        val search = handle.view.children().filterIsInstance<EditText>().single()
        search.setText(" iOrI ")
        assertEquals(listOf(0), handle.indices())
        assertEquals(0, changes)
        assertEquals(1, handle.view.children().count { it is ImageView })
        handle.view.button("全选").performClick()
        assertEquals(listOf(0, 1), handle.indices())
        handle.view.button("全不选").performClick()
        assertEquals(listOf(0), handle.indices())
        search.setText("20-3") // Captions and aliases both participate in search.
        assertEquals("伊织，14-3 / 20-3", handle.view.children().filterIsInstance<ViewGroup>()
            .single { it.contentDescription == "伊织，14-3 / 20-3" }.contentDescription)
        search.setText("不存在")
        assertTrue(handle.view.button(context.getString(R.string.picker_search_empty)).visibility == View.VISIBLE)
        handle.view.button("全不选").performClick()
        assertEquals(listOf(0), handle.indices())
        search.setText("")
        assertNotNull(handle.view.tile("未开放"))
    }

    @Test fun selectionLimitIncludesHiddenItemsAndDisabledItemsStayDisabled() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val handle = TilePicker.build(context, items, booleanArrayOf(true, false, false),
            TilePicker.Options(searchHint = "搜索", maxSelect = 1))
        val search = handle.view.children().filterIsInstance<EditText>().single()
        search.setText("Iori")
        val tile = handle.view.children().filterIsInstance<ViewGroup>().single { it.contentDescription == "伊织，14-3 / 20-3" }
        tile.performClick()
        assertEquals(listOf(0), handle.indices())
        handle.set(booleanArrayOf(false, false, false))
        tile.performClick()
        assertEquals(listOf(1), handle.indices())
        search.setText("")
        handle.view.tile("未开放").performClick()
        assertEquals(listOf(1), handle.indices())
    }

    @Test fun existingTextOnlyPickerKeepsItsDefaults() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val handle = TilePicker.build(context, listOf(TileItem("A"), TileItem("B")), booleanArrayOf(false, true))
        assertTrue(handle.view.children().none { it is EditText || it is ImageView })
        handle.view.tile("A").performClick()
        assertEquals(listOf(0, 1), handle.indices())
        handle.view.button("全不选").performClick()
        assertTrue(handle.indices().isEmpty())
    }

    @Test fun cancellingFilteredDialogDoesNotChangeCallerSelection() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val initial = booleanArrayOf(false, true, false)
        var submitted = false
        TilePicker.show(context, "选择", items, initial, TilePicker.Options(searchHint = "搜索")) { submitted = true }
        val dialog = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        val root = dialog.window!!.decorView
        root.children().filterIsInstance<EditText>().single().setText("优香")
        root.button("全选").performClick()
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
        assertArrayEquals(booleanArrayOf(false, true, false), initial)
        assertFalse(submitted)
    }
}
