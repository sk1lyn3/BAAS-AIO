package moe.baas.aio

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import androidx.annotation.MainThread
import rikka.shizuku.Shizuku

/**
 * Shizuku 13.1.5 clears every callback for the same tag on unbind, including pending
 * binds from a newer Activity. Keep one SDK callback and release it only when idle.
 * All registrations and callbacks run on the main thread.
 */
internal object BrokerConnections : ServiceConnection {
    private val clients = mutableSetOf<ServiceConnection>()

    @MainThread
    fun bind(context: Context, client: ServiceConnection) {
        val added = clients.add(client)
        try {
            Shizuku.bindUserService(SocketBroker.serviceArgs(context), this)
        } catch (error: Exception) {
            if (added) clients.remove(client)
            throw error
        }
    }

    @MainThread
    fun unbind(context: Context, client: ServiceConnection) {
        if (!clients.remove(client) || clients.isNotEmpty()) return
        try {
            Shizuku.unbindUserService(SocketBroker.serviceArgs(context), this, false)
        } catch (error: Exception) {
            android.util.Log.w("BaasBroker", "Cannot detach broker callback", error)
        }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        clients.toList().forEach { it.onServiceConnected(name, binder) }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        val disconnected = clients.toList()
        clients.clear()
        disconnected.forEach { it.onServiceDisconnected(name) }
    }
}
