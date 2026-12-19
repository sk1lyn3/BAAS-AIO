package moe.baas.aio

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ShopPickerTest {
    private fun migrate(bits: String, old: String, current: String) =
        ShopPicker.migrate(JSONArray(bits), JSONArray(old), JSONArray(current)).toString()

    @Test fun keepsOnlyExactOffersAfterAMove() {
        val selected = "[['A',5,'creditpoints'],['B',6],['C',7],['D',8]]"
        assertEquals("[1,0,0,0]", migrate("[1,1,1,1]", selected, "[['B',6],['A',5,'pyroxene'],['New',7],['C',9]]"))
    }

    @Test fun repeatedOffersCannotTransferBetweenSlots() {
        val old = "[['A',5],['A',5],['B',1]]"
        assertEquals("[0,1,1]", migrate("[0,1,1]", old, old))
        assertEquals("[0,1,0]", migrate("[0,1,1]", old, "[['A',5],['B',1],['A',5]]"))
    }

    @Test fun legacyListsMustHaveTheRightSize() {
        val goods = "[['A',1],['B',2]]"
        assertEquals("[1,0]", migrate("[1,0]", "[]", goods))
        assertEquals("[0,0]", migrate("[1,0,1]", "[]", goods))
        assertEquals("[0,1]", migrate("[2,1]", goods, goods))
    }
}
