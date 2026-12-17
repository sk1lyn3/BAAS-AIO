package moe.baas.aio

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.security.Signature

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateTest {
    private fun release(tag: String) = JSONObject().put("tag", tag).put("notes", "Release notes")

    @Test fun startupOnlyChecksPendingCore() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = CoreUpdater.root(context)
        val state = JSONObject().put("active", "external")
        for (pending in listOf(null, "", "new-core", null)) {
            CoreBundle.writeState(root, state.put("pending", pending ?: JSONObject.NULL))
            assertEquals(!pending.isNullOrEmpty(), CoreUpdater.needsStartupCheck(context))
        }
    }

    private fun signedChannel(app: JSONObject?, tamper: Boolean = false): CoreBundle.Updates {
        val entry = JSONObject().put("coreApi", 1).put("commit", "a".repeat(40))
            .put("commitTime", "2026-12-14T12:00:00Z").put("url", "https://example.com/core.zip")
            .put("zipSha256", "b".repeat(64)).put("size", 1024)
        val index = JSONObject().put("format", 1).put("packages", JSONArray().put(entry)).put("app", app)
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(index.toString().toByteArray()); sign()
        }
        if (tamper) index.getJSONObject("app").put("tag", "v9.9.9")
        return CoreBundle.updates(index.toString().toByteArray(), signature, listOf(keys.public), 1, 10400)
    }

    @Test fun signedChannelChecksBothVersions() {
        val channel = signedChannel(JSONObject().put("tag", "v1.4.0").put("notes", "新版说明"))
        assertEquals("a".repeat(40), channel.compatible?.commit)
        fun check(installed: String) = CoreUpdater.appUpdate(channel.app, installed)
        assertEquals(CoreUpdater.AppRelease("v1.4.0", "新版说明"), check("1.3.9"))
        assertNull(check("1.4.0"))
        assertNull(check("1.5.0"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingAppInfoKeepsCoreAvailableWithoutReportingAppAsCurrent() {
        val channel = signedChannel(null)
        assertEquals("a".repeat(40), channel.compatible?.commit)
        CoreUpdater.appUpdate(channel.app, "1.3.3")
    }

    @Test(expected = CoreBundle.Rejected::class)
    fun appTagIsCoveredByTheChannelSignature() {
        signedChannel(JSONObject().put("tag", "v1.4.0"), tamper = true)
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

    @Test(expected = IllegalStateException::class)
    fun previewReleaseIsRejected() {
        CoreUpdater.appUpdate(release("v1.4.0-beta"), "1.3.3")
    }
}
