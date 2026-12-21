package moe.baas.aio

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogSectionsTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun profile(id: String, name: String, server: String, title: String) {
        val root = File(context.filesDir, "profiles/$id").apply { mkdirs() }
        File(root, "profile.json").writeText("""{"name":"$name","server":"$server"}""")
        File(root, "event.json").writeText("""[{"func_name":"lesson","event_name":"$title"}]""")
    }

    @Test fun legacySchedulesKeepOwnersAndSplitExecutions() {
        profile("one", "学校", "日服", "日程")
        profile("two", "二号", "官服", "课程")
        val history = LogHistory(context, "now")
        var seq = 0L
        fun log(message: String, session: String = "old") {
            history.read(JSONObject().put("message", message).put("level", 1)
                .put("session", session).put("timeMs", ++seq).put("sequence", seq))
        }
        log("Managed profile: one")
        log("------------ Initializing All Data -------------")
        log("Scheduler : {")
        log("                current_task     : lesson")
        log("            }")
        log("current_task: [ lesson ] start")
        log("Retry Task lesson 1")
        log("Scheduler: lesson")
        log("current_task: [ lesson ] start")
        log("Managed profile: two")
        log("Scheduler: lesson · pre_task=['restart'] · post_task=['refresh_resources']")
        log("pre_task: [ restart ] start")
        log("current_task: [ lesson ] start")
        log("post_task: [ refresh_resources ] start")
        log("------------ Initializing All Data -------------")
        log("manual")
        log("current_task: [ future_core_task ] start", "new")
        val groups = history.window("", 0, emptySet()).groups
        assertEquals(listOf("检查/恢复游戏", "日程", "日程", "检查/恢复游戏", "检查/恢复游戏", "课程", "刷新资源", null, "future_core_task"),
            groups.map { it.section?.title })
        assertEquals(listOf("学校", "学校", "学校", "二号", "二号", "二号", "二号", null, ""),
            groups.map { it.section?.profile })
        assertEquals(5, groups[1].hits.size)
        assertEquals(2, history.window("JP 课程表", 0, emptySet()).groups.size)
        assertEquals(1, history.window("二号 课程表 start", 0, emptySet()).count)
        assertEquals(0, history.window("学校 manual", 0, emptySet()).count)
    }

    @Test fun namesSurviveRenameAndOnlyMatchingRunExpands() {
        profile("one", "旧名字", "国际服", "日程")
        TaskLog.attach(context.filesDir)
        val gate = TaskGate(context)
        gate.logProfile("/profiles/one", "explore_normal_task")
        gate.log(1, "scan")
        gate.log(3, "trace\nerror line\r\n")
        gate.logTask("lesson")
        gate.log(2, "notice")
        gate.log(1, "ok")
        TaskRuntime.appendLog(1, "independent")
        val bytes = ByteArrayOutputStream().also { TaskLog.exportTo(it) }.toByteArray()
        val lines = bytes.toString(Charsets.UTF_8).lineSequence().filter { it.isNotEmpty() }.toList().takeLast(5).map(::JSONObject)
        assertEquals(5, lines.size)
        assertTrue(lines.all { it.has("timeMs") && it.has("sequence") && it.has("session") })
        assertTrue(lines[0].has("section"))
        assertFalse(lines[1].has("section"))
        assertEquals("trace\nerror line", lines[1].getString("message"))
        profile("one", "新名字", "日服", "改名")
        TaskLog.releaseHistory()
        val match = TaskLog.tail("  旧名字   global 普通图 TRACE ", 3, context = context)
        val group = match.groups.single()
        assertTrue(group.expandable)
        val open = TaskLog.tail("旧名字 global 普通图 TRACE", 3, setOf(requireNotNull(group.section)), context)
        assertEquals(1, open.count)
        assertEquals(2, open.groups.single().expanded!!.size)
        assertEquals(2, TaskLog.tail("旧名字 日程", 0).count)
        assertEquals(0, TaskLog.tail("新名字", 0).count)
        assertEquals(0, TaskLog.tail("旧名字 independent", 0).count)
    }
}
