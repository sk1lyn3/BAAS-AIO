package moe.baas.aio

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateTest {
    private fun release(tag: String, prerelease: Boolean = false) = JSONObject()
        .put("tag_name", tag).put("body", "Release notes")
        .put("draft", false).put("prerelease", prerelease).toString()

    @Test fun startupOnlyChecksPendingCore() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = CoreUpdater.root(context)
        val state = JSONObject().put("active", "external")
        for (pending in listOf(null, "", "new-core", null)) {
            CoreBundle.writeState(root, state.put("pending", pending ?: JSONObject.NULL))
            assertEquals(!pending.isNullOrEmpty(), CoreUpdater.needsStartupCheck(context))
        }
    }

    @Test fun comparesVersionComponentsNumerically() {
        assertEquals("v1.3.10", CoreUpdater.appUpdate(release("v1.3.10"), "1.3.9")?.tag)
        assertEquals("v1.4.0", CoreUpdater.appUpdate(release("v1.4.0"), "1.3.99")?.tag)
        assertEquals("Release notes", CoreUpdater.appUpdate(release("v2.0.0"), "1.3.3")?.notes)
    }

    @Test fun sameOrOlderReleaseIsNotOffered() {
        assertNull(CoreUpdater.appUpdate(release("v1.3.3"), "1.3.3"))
        assertNull(CoreUpdater.appUpdate(release("v1.3.2"), "1.3.3"))
        assertNull(CoreUpdater.appUpdate(release("v1.3.10"), "1.4.0"))
    }

    @Test(expected = IllegalStateException::class)
    fun coreReleaseCannotBeReportedAsAnAppVersion() {
        CoreUpdater.appUpdate(release("core-db0a488"), "1.3.3")
    }

    @Test(expected = IllegalArgumentException::class)
    fun previewReleaseIsRejected() {
        CoreUpdater.appUpdate(release("v1.4.0", prerelease = true), "1.3.3")
    }
}
