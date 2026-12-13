package moe.baas.aio.companion

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.SystemClock
import android.os.Process
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

object SystemAccess {
    const val DISPLAY_NONE = -1
    private const val INJECT_ASYNC = 0
    private const val INJECT_WAIT_FOR_FINISH = 2
    private val cancelFlags = if (android.os.Build.VERSION.SDK_INT >= 33) MotionEvent.FLAG_CANCELED else 0

    internal data class InjectionFailure(val message: String, val downRejected: Boolean = false)
    private val injectionError = ThreadLocal<InjectionFailure>()
    internal fun lastInjectionError() = injectionError.get()

    private var systemContext: Context? = null
    private var injectInputEventMethod: Method? = null
    private var setDisplayIdMethod: Method? = null
    private val powerService by lazy {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "power")
        Class.forName("android.os.IPowerManager\$Stub")
            .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
    }
    private val userActivityMethod by lazy {
        val type = Class.forName("android.os.IPowerManager")
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            type.getMethod("userActivity", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        } else {
            type.getMethod("userActivity", Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }
    }

    @SuppressLint("PrivateApi")
    fun userActivity(displayId: Int) {
        require(displayId >= 0) { "No display for user activity" }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                userActivityMethod.invoke(powerService, displayId, SystemClock.uptimeMillis(), 0, 0)
            } else {
                userActivityMethod.invoke(powerService, SystemClock.uptimeMillis(), 0, 0)
            }
        } catch (error: InvocationTargetException) {
            throw IllegalStateException("Cannot refresh activity for display $displayId: ${error.targetException}", error.targetException)
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    @Synchronized fun context(): Context {
        systemContext?.let { return it }
        try {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getDeclaredMethod("currentActivityThread").invoke(null)
                ?: at.getDeclaredMethod("systemMain").invoke(null)
            val base = thread.javaClass.getDeclaredMethod("getSystemContext").invoke(thread) as Context
            // ADB user services run as shell; Android checks the calling UID against this package.
            val context = if (Process.myUid() == Process.SHELL_UID) {
                base.createPackageContext("com.android.shell", 0)
            } else base
            systemContext = context
            return context
        } catch (e: Exception) {
            throw IllegalStateException("Unable to obtain system context", e)
        }
    }

    fun displayManager() = context().getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun launchOnDisplay(packageName: String?, activityName: String?, displayId: Int): Boolean {
        if (displayId == DISPLAY_NONE || packageName.isNullOrBlank()) return false
        try {
            context().packageManager.getApplicationInfo(packageName.trim(), 0)
        } catch (_: PackageManager.NameNotFoundException) { return false }
        val component = resolveComponent(packageName, activityName)
            ?: return startViaAm(packageName, activityName, displayId)
        return try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            val options = ActivityOptions.makeBasic().apply { launchDisplayId = displayId }
            // A Shizuku user service has no registered application thread. Start as shell directly.
            val manager = Class.forName("android.app.ActivityManagerNative")
                .getDeclaredMethod("getDefault").invoke(null)
            val method = manager.javaClass.getMethod(
                "startActivityAsUser", Class.forName("android.app.IApplicationThread"), String::class.java,
                Intent::class.java, String::class.java, android.os.IBinder::class.java, String::class.java,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Class.forName("android.app.ProfilerInfo"), android.os.Bundle::class.java,
                Int::class.javaPrimitiveType,
            )
            val result = method.invoke(manager, null, "com.android.shell", intent, null, null, null,
                0, 0, null, options.toBundle(), -2) as Int
            check(result >= 0) { "ActivityManager rejected launch: result=$result" }
            Log.i("BaasRuntime", "Binder launch succeeded: target=$component display=$displayId result=$result")
            true
        } catch (error: Throwable) {
            val cause = (error as? InvocationTargetException)?.targetException ?: error
            Log.w("BaasRuntime", "Binder launch failed: target=$component display=$displayId; falling back to am", cause)
            startViaAm(component.flattenToString(), displayId)
        }
    }

    private fun resolveComponent(packageName: String, activityName: String?): ComponentName? {
        val pkg = packageName.trim()
        if (!activityName.isNullOrBlank()) {
            val cls = activityName.trim()
            return ComponentName(pkg, if (cls.startsWith(".")) pkg + cls else cls)
        }
        try {
            val pm = context().packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
            pm.queryIntentActivities(intent, 0).firstOrNull()?.activityInfo?.let {
                return ComponentName(it.packageName, it.name)
            }
            return pm.getLaunchIntentForPackage(pkg)?.component
        } catch (_: Throwable) { return null }
    }

    private fun startViaAm(packageName: String, activityName: String?, displayId: Int): Boolean {
        if (!activityName.isNullOrBlank()) {
            val cls = if (activityName.startsWith(".")) packageName + activityName else activityName
            return startViaAm("$packageName/$cls", displayId)
        }
        return startViaAm(packageName, displayId)
    }

    private fun startViaAm(target: String, displayId: Int): Boolean = try {
        val args = listOf("am", "start", "--display", displayId.toString(), "-f", "0x10800000") + if (target.contains('/')) {
            listOf("-n", target)
        } else {
            listOf("-a", Intent.ACTION_MAIN, "-c", Intent.CATEGORY_LAUNCHER, "-p", target)
        }
        val process = ProcessBuilder(args).redirectErrorStream(true).start()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroy()
            false
        } else {
            val text = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            process.exitValue() == 0 && !text.contains("Error:") && !text.contains("Exception")
        }
    } catch (_: Throwable) { false }

    fun click(displayId: Int, x: Int, y: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = motion(now, now, MotionEvent.ACTION_DOWN, x, y)
        var up: MotionEvent? = null
        var released = false
        try {
            if (!inject(down, displayId, INJECT_WAIT_FOR_FINISH)) return false
            SystemClock.sleep(50)
            up = motion(now, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)
            // An accepted DOWN may dismiss its window; queue release without retrying the press.
            released = inject(up, displayId, INJECT_ASYNC)
            return released
        } finally {
            if (!released) {
                // A failed result does not prove DOWN was undelivered. Cancel, never replay it.
                val failure = lastInjectionError()
                try { cancelTouch(down, displayId, INJECT_ASYNC) }
                finally { injectionError.set(failure) }
            }
            down.recycle()
            up?.recycle()
        }
    }

    internal fun cancelTouch(last: MotionEvent, displayId: Int, mode: Int = INJECT_WAIT_FOR_FINISH) {
        val properties = Array(last.pointerCount) { MotionEvent.PointerProperties().also { p -> last.getPointerProperties(it, p) } }
        val coords = Array(last.pointerCount) { MotionEvent.PointerCoords().also { p -> last.getPointerCoords(it, p) } }
        val cancel = MotionEvent.obtain(last.downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL,
            last.pointerCount, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, cancelFlags)
        try { inject(cancel, displayId, mode) }
        finally { cancel.recycle() }
    }

    fun swipe(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): Boolean {
        val duration = maxOf(80, durationMs)
        val downTime = SystemClock.uptimeMillis()
        val down = motion(downTime, downTime, MotionEvent.ACTION_DOWN, x1, y1)
        try {
            if (!inject(down, displayId, INJECT_WAIT_FOR_FINISH)) return false
        } finally { down.recycle() }
        val endTime = downTime + duration
        var success = true
        while (SystemClock.uptimeMillis() < endTime) {
            val p = minOf(1f, (SystemClock.uptimeMillis() - downTime) / duration.toFloat())
            val move = motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE,
                Math.round(x1 + (x2 - x1) * p), Math.round(y1 + (y2 - y1) * p))
            try {
                if (!inject(move, displayId, INJECT_ASYNC)) {
                    success = false
                    break
                }
            } finally { move.recycle() }
            SystemClock.sleep(minOf(16L, maxOf(1L, endTime - SystemClock.uptimeMillis())))
        }
        val up = motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2, y2)
        try {
            val released = inject(up, displayId, INJECT_WAIT_FOR_FINISH)
            return success && released
        } finally { up.recycle() }
    }

    fun keyEvent(displayId: Int, keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        if (!inject(down, displayId, INJECT_WAIT_FOR_FINISH)) return false
        SystemClock.sleep(20)
        val up = KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0)
        return inject(up, displayId, INJECT_WAIT_FOR_FINISH)
    }

    fun pinch(displayId: Int, cx: Int, cy: Int, start: Int, end: Int, duration: Int): Boolean {
        val downTime = SystemClock.uptimeMillis()
        var active = 0
        var spread = start.toFloat()
        try {
            if (!touchPointers(displayId, downTime, MotionEvent.ACTION_DOWN, cx, cy, spread, 1)) return false
            active = 1
            if (!touchPointers(displayId, downTime,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    cx, cy, spread, 2)) return false
            active = 2
            val deadline = downTime + duration
            while (SystemClock.uptimeMillis() < deadline) {
                val p = minOf(1f, (SystemClock.uptimeMillis() - downTime) / duration.toFloat())
                spread = start + (end - start) * p
                if (!touchPointers(displayId, downTime, MotionEvent.ACTION_MOVE, cx, cy, spread, 2)) return false
                SystemClock.sleep(minOf(16L, maxOf(1L, deadline - SystemClock.uptimeMillis())))
            }
            spread = end.toFloat()
            if (!touchPointers(displayId, downTime, MotionEvent.ACTION_MOVE, cx, cy, spread, 2)) return false
            if (!touchPointers(displayId, downTime,
                    MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    cx, cy, spread, 2)) return false
            active = 1
            if (!touchPointers(displayId, downTime, MotionEvent.ACTION_UP, cx, cy, spread, 1)) return false
            active = 0
            return true
        } finally {
            if (active > 0) touchPointers(displayId, downTime, MotionEvent.ACTION_CANCEL, cx, cy, spread, active)
        }
    }

    private fun touchPointers(displayId: Int, downTime: Long, action: Int,
                              cx: Int, cy: Int, spread: Float, count: Int): Boolean {
        val properties = Array(count) { i ->
            MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().apply {
                x = cx + if (i == 0) -spread else spread
                y = cy.toFloat()
                pressure = 1f
                size = 1f
            }
        }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count,
            properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN,
            if (action == MotionEvent.ACTION_CANCEL) cancelFlags else 0)
        try { return inject(event, displayId, INJECT_WAIT_FOR_FINISH) }
        finally { event.recycle() }
    }

    private fun motion(downTime: Long, eventTime: Long, action: Int, x: Int, y: Int) =
        MotionEvent.obtain(downTime, eventTime, action, x.toFloat(), y.toFloat(), 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }

    @SuppressLint("PrivateApi", "SoonBlockedPrivateApi")
    internal fun inject(event: InputEvent, displayId: Int, mode: Int): Boolean {
        injectionError.remove()
        val action = if (event is MotionEvent) MotionEvent.actionToString(event.action) else "key"
        val detail = "display=$displayId action=$action mode=$mode"
        if (displayId == DISPLAY_NONE) {
            injectionError.set(InjectionFailure("No display: $detail"))
            return false
        }
        return try {
            val setDisplay = setDisplayIdMethod ?: InputEvent::class.java
                .getMethod("setDisplayId", Int::class.javaPrimitiveType).also { setDisplayIdMethod = it }
            setDisplay.invoke(event, displayId)
            val injectInput = injectInputEventMethod ?: InputManager::class.java
                .getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
                .also { injectInputEventMethod = it }
            val manager = context().getSystemService(Context.INPUT_SERVICE) as InputManager
            (injectInput.invoke(manager, event, mode) as Boolean).also { accepted ->
                if (!accepted) injectionError.set(InjectionFailure(
                    "Android rejected injection (delivery unknown): $detail",
                    downRejected = event is MotionEvent && event.actionMasked == MotionEvent.ACTION_DOWN
                ))
            }
        } catch (error: Throwable) {
            val cause = if (error is InvocationTargetException) error.targetException else error
            injectionError.set(InjectionFailure("${cause.javaClass.simpleName}: ${cause.message}; $detail (delivery unknown)"))
            false
        }
    }
}
