package moe.baas.aio

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowDialog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HardStagesTest {
    @Test fun existingPlanSelectsEachStageIndependently() {
        assertEquals(listOf("14-3"), HardStages.selected("14-3-1"))
        assertEquals(listOf("14-3", "20-3"), HardStages.selected("14-3-1,20-3-max"))
    }

    @Test fun newStagesDefaultToThreeWhileExistingCountsSurvive() {
        assertEquals("14-3-3,20-3-3", HardStages.update("", listOf("14-3", "20-3")))
        assertEquals("14-3-1,20-3-3", HardStages.update("14-3-1", listOf("14-3", "20-3")))
        assertEquals("14-3-1,8-3-max,20-3-3",
            HardStages.update("14-3-1,8-3-max", listOf("14-3", "8-3", "20-3", "20-3")))
    }

    @Test fun deselectingOneStageDoesNotRemoveTheOtherStageForThatStudent() {
        assertEquals("20-3-2", HardStages.update("14-3-1,20-3-2", listOf("20-3")))
        assertEquals("", HardStages.update("14-3-1,20-3-2", emptyList()))
    }

    @Test fun untouchedPlanPreservesFormattingAndManuallyConfiguredStages() {
        val original = " 014-3-2，30-3-max "
        assertEquals(listOf("14-3", "30-3"), HardStages.selected(original))
        assertEquals(original, HardStages.update(original, HardStages.selected(original)))
        assertEquals("30-3-max,20-3-3", HardStages.update("30-3-max", listOf("30-3", "20-3")))
        assertEquals("manual,14-3-3", HardStages.update("manual", listOf("14-3")))
    }

    @Test fun countsAreBoundToStagesAndPreserveUntouchedManualEntries() {
        val original = " 014-3-1，manual,20-3-max,5-1-2,5-1-1"
        val runs = HardStages.counts(original)
        assertEquals(mapOf("14-3" to 1, "20-3" to 3, "5-1" to 3), runs)
        val selection = runs.keys.toList()
        assertEquals(original, HardStages.update(original, selection, runs))
        assertEquals("14-3-2,manual,20-3-max,5-1-2,5-1-1,6-2-1",
            HardStages.update(original, selection + "6-2", mapOf("14-3" to 2, "6-2" to 1)))
        assertEquals(" 014-3-1,manual,20-3-2,5-1-1",
            HardStages.update(original, selection, mapOf("20-3" to 2, "5-1" to 1)))
        for (count in listOf(0, 4)) assertThrows(IllegalArgumentException::class.java) {
            HardStages.update("", listOf("1-1"), mapOf("1-1" to count))
        }
    }

    @Test fun invalidDropTablesAreRejected() {
        for (text in listOf("""{"10006":["14-4"]}""", """{"10006":["14-3"],"10002":["14-3"]}""")) {
            assertThrows(IllegalArgumentException::class.java) { HardStages.read(text) }
        }
    }

    @Test fun cachedIndexesSortStagesNumericallyAndRetainUnknownStudents() {
        val student = StudentCatalog.Student("10006", "伊织", "10006", listOf("Iori", "イオリ"), null, null)
        val constructor = StudentCatalog::class.java.getDeclaredConstructor(List::class.java, Map::class.java)
            .apply { isAccessible = true }
        val catalog = constructor.newInstance(listOf(student), mapOf(
            "10006" to listOf("14-3", "2-3"), "99999" to listOf("10-1")))
        assertSame(student, catalog.byId["10006"])
        assertSame(student, catalog.lessonById["10006"])
        assertSame(student, catalog.hardStudentsByStage["14-3"])
        assertEquals(listOf("2-3", "10-1", "14-3"), catalog.hardStudentsByStage.keys.toList())
        assertTrue(catalog.hardStudentsByStage.containsKey("10-1"))
        assertNull(catalog.hardStudentsByStage["10-1"])
        assertEquals("10006", catalog.resolveLesson("Ｉｏｒｉ"))
    }

    @Test fun pickerReflectsTheExistingStageAndShowsOnlyStageNumbers() {
        val context = Robolectric.buildActivity(Activity::class.java).setup().get()
        val student = StudentCatalog.Student("10006", "伊织", "10006", listOf("伊织", "Iori"),
            ColorDrawable(Color.BLUE), StudentCatalog.AttackType.PIERCE)
        val constructor = StudentCatalog::class.java.getDeclaredConstructor(List::class.java, Map::class.java)
            .apply { isAccessible = true }
        val cache = StudentCatalog::class.java.getDeclaredField("cached").apply { isAccessible = true }
        val previous = cache.get(null)
        try {
            cache.set(null, constructor.newInstance(listOf(student), mapOf("10006" to listOf("14-3", "20-3"))))
            var result: String? = null
            StudentPicker.showHard(context, context.getString(R.string.hard_stage_picker), "14-3-1",
                onManual = { fail("Unexpected manual fallback") }, onDone = { result = it })
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val root = dialog.window!!.decorView
            // The recycled portrait registers its selection updates on window attachment.
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(root.isAttachedToWindow)
            root.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.AT_MOST))
            root.layout(0, 0, 900, root.measuredHeight)
            fun View.nodes(): List<View> = listOf(this) + if (this is ViewGroup)
                (0 until childCount).flatMap { getChildAt(it).nodes() } else emptyList()
            val nodes = root.nodes()
            val text = nodes.filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(context.getString(R.string.hard_stage_count, 1) in text)
            // Stage labels are painted on the portrait. Verify the actual drawing calls, separately
            // from the accessibility descriptions, which also contain the student's name.
            val titles = mutableListOf<String>()
            val canvas = object : Canvas(Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                    titles.add(text)
                    super.drawText(text, x, y, paint)
                }
            }
            nodes.filterIsInstance<ImageView>().forEach { it.draw(canvas) }
            assertEquals(listOf("14-3", "20-3"), titles)
            assertFalse("伊织" in text)
            fun View.checked() = nodes().filterIsInstance<TextView>()
                .any { it.visibility == View.VISIBLE && it.text == "✓" }
            // GridView uses child.isSelected for keyboard focus, independently of the check mark.
            assertTrue(nodes.single { it.contentDescription == "14-3，伊织" }.checked())
            val other = nodes.single { it.contentDescription == "20-3，伊织" }
            assertFalse(other.checked())
            fun control(text: String) = root.nodes().single { it.contentDescription == text }
            assertFalse(control("减少14-3 扫荡次数").isEnabled)
            assertTrue(root.nodes().none { it.contentDescription == "减少20-3 扫荡次数" })
            other.performClick()
            assertFalse(control("增加20-3 扫荡次数").isEnabled)
            control("减少20-3 扫荡次数").performClick()
            control("增加14-3 扫荡次数").performClick()
            control("减少14-3 扫荡次数").performClick()
            root.nodes().filterIsInstance<android.widget.EditText>().single().setText("Iori")
            assertTrue(other.checked())
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals("14-3-1,20-3-2", result)
        } finally { cache.set(null, previous) }
    }

}
