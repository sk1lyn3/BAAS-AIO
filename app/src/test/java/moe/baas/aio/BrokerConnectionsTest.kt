package moe.baas.aio

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import rikka.shizuku.Shizuku
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BrokerConnectionsTest {
    private class Client : ServiceConnection {
        var connected = 0
        var disconnected = 0
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { connected++ }
        override fun onServiceDisconnected(name: ComponentName) { disconnected++ }
    }

    // Exercise the real SDK's per-tag callback list, substituting just the remote Shizuku server.
    @Test fun lateHomeReleaseCannotCancelTheNextPreviewOrTask() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = Shizuku::class.java.getDeclaredField("service").apply { isAccessible = true }
        val previous = service.get(null)
        var remote: Any? = null
        val fake = Proxy.newProxyInstance(service.type.classLoader, arrayOf(service.type)) { _, method, args ->
            when (method.name) {
                "addUserService" -> { remote = args!![0]; 0 }
                "getVersion" -> 13
                else -> error(method.name)
            }
        }
        fun signal(method: String, vararg args: Any) {
            val target = checkNotNull(remote)
            target.javaClass.methods.single { it.name == method }.apply {
                isAccessible = true
                invoke(target, *args)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }
        val old = Client()
        val home = Client()
        val task = Client()
        service.set(null, fake)
        try {
            BrokerConnections.bind(context, old)
            signal("connected", Binder())
            BrokerConnections.bind(context, home)
            BrokerConnections.unbind(context, old)
            signal("connected", Binder())
            assertEquals(1, old.connected)
            assertEquals(1, home.connected)
            BrokerConnections.bind(context, task)
            BrokerConnections.unbind(context, home)
            BrokerConnections.unbind(context, old)
            signal("connected", Binder())
            assertEquals(1, home.connected)
            assertEquals(1, task.connected)
            signal("died")
            assertEquals(1, task.disconnected)
            assertEquals(0, home.disconnected)
            BrokerConnections.bind(context, home)
            signal("connected", Binder())
            assertEquals(2, home.connected)
            assertEquals(1, task.connected)
            BrokerConnections.unbind(context, home)
            signal("connected", Binder())
            assertEquals(2, home.connected)
        } finally {
            listOf(old, home, task).forEach { BrokerConnections.unbind(context, it) }
            service.set(null, previous)
        }
    }
}
