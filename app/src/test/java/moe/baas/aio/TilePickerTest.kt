package moe.baas.aio

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridView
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

    @Test fun cachedAliasesSkipNormalizationAndKeepLabelsAndCaptionsSearchable() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val student = StudentCatalog.Student("10006", "伊织", "10006", listOf("Iori", "イオリ"), null, null)
        val normalized = mutableListOf<String>()
        val handle = TilePicker.build(context, listOf(
            TileItem("14-3", "伊织", normalizedSearchTerms = student.searchTerms),
            TileItem("20-1", "优香", searchText = "Yuuka")), BooleanArray(2),
            TilePicker.Options(searchHint = "搜索", normalizeSearch = {
                normalized += it; StudentCatalog.normalize(it)
            }))
        assertFalse("Iori" in normalized || "イオリ" in normalized)
        assertTrue("Yuuka" in normalized) // Existing callers still use raw search text.
        val search = handle.view.children().filterIsInstance<EditText>().single()
        for (query in listOf("Ｉｏｒｉ", "イオリ", "14-3", "伊织")) {
            search.setText(query)
            assertNotNull(handle.view.children().filterIsInstance<ViewGroup>()
                .single { it.contentDescription == "14-3，伊织" })
        }
        search.setText("Yuuka")
        assertNotNull(handle.view.children().filterIsInstance<ViewGroup>()
            .single { it.contentDescription == "20-1，优香" })
    }

    @Test fun selectionReusesTileBackgroundsWhileUpdatingTheSelectionLimit() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val handle = TilePicker.build(context, listOf(TileItem("A"), TileItem("B")), BooleanArray(2),
            TilePicker.Options(maxSelect = 1))
        val first = handle.view.tile("A"); val second = handle.view.tile("B")
        val firstBackground = first.background; val secondBackground = second.background
        assertNotSame(firstBackground, secondBackground)
        first.performClick()
        assertFalse(second.isEnabled)
        first.performClick()
        assertTrue(second.isEnabled)
        handle.set(booleanArrayOf(false, true))
        assertFalse(first.isEnabled)
        assertEquals(listOf(1), handle.indices())
        assertSame(firstBackground, first.background)
        assertSame(secondBackground, second.background)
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

    @Test fun imageCardsPreserveTapPriorityWhileSearching() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val students = listOf(
            TileItem("春香（礼服）", image = ColorDrawable(Color.RED), searchText = "礼服遥香\n遥香（礼服）"),
            TileItem("春香（新年）", image = ColorDrawable(Color.BLUE), searchText = "新年遥香\n遥香（新年）"),
        )
        val handle = TilePicker.build(context, students, booleanArrayOf(false, false),
            TilePicker.Options(orderedSelection = true, imageAspectRatio = 404f / 456f,
                searchHint = "搜索", normalizeSearch = StudentCatalog::normalize))
        context.setContentView(handle.view)
        fun layout() {
            handle.view.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.AT_MOST))
            handle.view.layout(0, 0, 900, handle.view.measuredHeight)
        }
        layout()
        handle.view.tile("春香（新年）").performClick(); handle.view.tile("春香（礼服）").performClick()
        assertEquals(listOf(1, 0), handle.indices())
        val search = handle.view.children().filterIsInstance<EditText>().single()
        val fullHeight = handle.view.tile("春香（礼服），优先级 2").measuredHeight
        search.setText("遥香(礼服)"); layout()
        assertEquals(listOf(1, 0), handle.indices())
        val dress = handle.view.tile("春香（礼服），优先级 2")
        assertEquals(fullHeight, dress.measuredHeight)
        assertTrue(dress.children().filterIsInstance<TextView>().any { it.text == "2" })
        dress.performClick(); dress.performClick()
        assertEquals(listOf(1, 0), handle.indices())
        search.setText(""); layout()
        handle.view.tile("春香（新年），优先级 1").performClick()
        handle.view.tile("春香（新年）").performClick()
        assertEquals(listOf(0, 1), handle.indices())
        val portrait = handle.view.tile("春香（礼服），优先级 1").children().filterIsInstance<ImageView>().single()
        assertTrue(portrait.measuredHeight > portrait.measuredWidth)
    }

    @Test fun separateFootersReserveOnlySelectedRowsWithoutShrinkingPortraits() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val items = List(12) { TileItem("stage $it") }
        val handle = TilePicker.build(context, items, BooleanArray(items.size), TilePicker.Options(
            imageAspectRatio = 404f / 456f, keepSelectedVisible = true, bulkActions = false,
            selectedFooter = { UiTheme.text(context, "runs $it") }))
        val root = handle.view
        context.setContentView(root)
        val grid = root.children().filterIsInstance<GridView>().single()
        fun layout() {
            root.measure(View.MeasureSpec.makeMeasureSpec(UiTheme.dp(context, 320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.AT_MOST))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        layout()
        val height = root.tile("stage 0").height
        val normal = grid.getChildAt(0).height
        for (count in listOf(1, 4, 5, 4, 0)) {
            handle.set(BooleanArray(items.size) { it < count })
            layout()
            val cells = (0 until grid.childCount).map { grid.getChildAt(it) }
            assertTrue(cells.size >= 9)
            assertEquals(count, root.children().filterIsInstance<TextView>().count { it.text.startsWith("runs ") })
            cells.forEachIndexed { i, cell ->
                val portrait = root.tile("stage $i")
                assertEquals(height, portrait.height)
                assertEquals(cells[i / 4 * 4].height, cell.height)
                val rowHasSelection = i / 4 * 4 < count
                assertEquals(rowHasSelection, cell.height > normal)
                if (i < count) assertTrue(root.button("runs $i").top > portrait.bottom)
            }
        }
    }

    @Test fun largePortraitRosterCreatesVisibleCardsAndRebindsSearchResults() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val roster = (0 until 284).map { TileItem("Student $it", image = ColorDrawable(Color.RED)) }
        val handle = TilePicker.build(context, roster, BooleanArray(roster.size),
            TilePicker.Options(imageAspectRatio = 404f / 456f, searchHint = "搜索"))
        assertTrue(handle.view.children().none { it is ImageView })
        context.setContentView(handle.view)
        fun layout() {
            handle.view.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.AT_MOST))
            handle.view.layout(0, 0, 900, handle.view.measuredHeight)
        }
        layout()
        val grid = handle.view.children().filterIsInstance<GridView>().single()
        assertTrue(grid.childCount in 1..40)
        val search = handle.view.children().filterIsInstance<EditText>().single()
        search.setText("Student 283"); layout()
        handle.view.tile("Student 283").performClick()
        assertEquals(listOf(283), handle.indices())
        search.setText("Student 0"); layout()
        handle.view.tile("Student 0").performClick()
        assertEquals(listOf(0, 283), handle.indices())
        assertEquals(1, grid.childCount)
    }
    @Test fun attributeAndSearchFiltersKeepChosenItemsInPriorityOrder() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val roster = listOf(
            TileItem("Selected burst", filterKey = "Explosion"),
            TileItem("Mystic", filterKey = "Mystic"),
            TileItem("Sonic", filterKey = "Sonic"),
            TileItem("Unrecognized saved name"),
        )
        val handle = TilePicker.build(context, roster, booleanArrayOf(true, false, false, true),
            TilePicker.Options(imageAspectRatio = 404f / 456f, orderedSelection = true,
                keepSelectedVisible = true, searchHint = "搜索",
                filters = listOf(TilePicker.Filter(null, "全部"), TilePicker.Filter("Mystic", "神秘"))))
        context.setContentView(handle.view)
        fun layout() {
            handle.view.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.AT_MOST))
            handle.view.layout(0, 0, 900, handle.view.measuredHeight)
        }
        layout()
        val grid = handle.view.children().filterIsInstance<GridView>().single()
        fun results() = (0 until grid.adapter.count).map { grid.adapter.getItemId(it).toInt() }
        handle.view.button("神秘").performClick(); layout()
        assertEquals(listOf(0, 3, 1), results())
        val search = handle.view.children().filterIsInstance<EditText>().single()
        search.setText("not found"); layout()
        assertEquals(listOf(0, 3), results())
        assertEquals(listOf(0, 3), handle.indices())
        handle.view.tile("Selected burst，优先级 1").performClick(); layout()
        assertEquals(listOf(3), results())
        handle.view.tile("Unrecognized saved name，优先级 1").performClick(); layout()
        assertTrue(results().isEmpty())
        assertEquals(View.VISIBLE, handle.view.button(context.getString(R.string.picker_search_empty)).visibility)
        search.setText(""); layout()
        assertEquals(listOf(1), results()) // The category is retained when the query is cleared.
        handle.view.tile("Mystic").performClick(); layout()
        handle.view.button("全部").performClick(); layout()
        assertEquals(listOf(1, 0, 2, 3), results())
        assertEquals(listOf(1), handle.indices())
    }

    @Test fun placeholderKeepsThePortraitAndFillsItsTransparentEdges() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val image = ImageView(context).apply {
            setImageResource(R.drawable.student_placeholder)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        image.measure(View.MeasureSpec.makeMeasureSpec(252, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(204, View.MeasureSpec.EXACTLY))
        image.layout(0, 0, 252, 204)
        val bitmap = Bitmap.createBitmap(252, 204, Bitmap.Config.ARGB_8888)
        image.draw(Canvas(bitmap))
        val background = Color.rgb(92, 99, 106)
        listOf(0 to 0, 251 to 0, 0 to 203, 251 to 203).forEach { (x, y) ->
            assertEquals(background, bitmap.getPixel(x, y))
        }
        assertNotEquals(background, bitmap.getPixel(126, 100))
    }

}
