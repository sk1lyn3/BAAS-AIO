package moe.baas.aio.companion

import android.net.LocalServerSocket
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import kotlin.concurrent.thread

/** Protocol v1: u32 big-endian JSON length, JSON, then payloadBytes binary bytes. */
class CompanionSocketServer(private val service: CompanionUserService) : AutoCloseable {
    private val listener = LocalServerSocket("baas-aio-companion-v1")
    private val clients = ConcurrentHashMap.newKeySet<ParcelFileDescriptor>()
    private val slots = Semaphore(4)
    @Volatile private var closed = false

    init { thread(name = "baas-socket-accept", isDaemon = true) { acceptLoop() } }

    private fun acceptLoop() {
        while (!closed) {
            try {
                val socket = listener.accept()
                val uid = socket.peerCredentials.uid
                socket.use {
                    // The public listener remains restricted to ADB/root.
                    if (uid != 0 && uid != 2000) {
                        Log.d("BaasSocket", "Rejected client uid=$uid")
                    } else attach(ParcelFileDescriptor.dup(socket.fileDescriptor))
                }
            } catch (e: IOException) {
                if (!closed) Log.e("BaasSocket", "Accept failed", e)
            }
        }
    }

    /** Takes ownership on both acceptance and rejection; shares the listener's connection limit. */
    @Synchronized fun attach(descriptor: ParcelFileDescriptor): Boolean {
        if (closed || !slots.tryAcquire(500, TimeUnit.MILLISECONDS)) {
            descriptor.close()
            return false
        }
        clients.add(descriptor)
        Log.d("BaasSocket", "Accepted client active=${clients.size}")
        try {
            thread(name = "baas-socket-client", isDaemon = true) { serve(descriptor) }
        } catch (error: Throwable) {
            clients.remove(descriptor)
            slots.release()
            descriptor.close()
            throw error
        }
        return true
    }

    private fun serve(descriptor: ParcelFileDescriptor) {
        try {
            val fd = descriptor.fileDescriptor
            val input = DataInputStream(FileInputStream(fd))
            val output = DataOutputStream(FileOutputStream(fd))
            Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDTIMEO,
                StructTimeval.fromMillis(30_000))
            while (!closed) {
                // Idle input channels can remain unused throughout a battle.
                Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVTIMEO,
                    StructTimeval.fromMillis(0))
                val first = input.read()
                if (first == -1) break
                Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVTIMEO,
                    StructTimeval.fromMillis(30_000))
                val length = try {
                    (first shl 24) or (input.readUnsignedByte() shl 16) or
                        (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                } catch (_: EOFException) { break }
                if (length !in 1..65536) throw IOException("Invalid request length")
                val body = ByteArray(length)
                input.readFully(body)
                val request = JSONObject(String(body, Charsets.UTF_8))
                var payload = ByteArray(0)
                val response = try {
                    require(request.optInt("apiVersion", 1) == 1) { "Unsupported API version" }
                    if (request.optString("cmd") == "screenshot") {
                        val frame = service.captureFrame()
                        payload = frame.png
                        frame.metadata().put("ok", true).put("cmd", "screenshot")
                            .put("requestId", request.optString("requestId", "")).put("apiVersion", 1)
                    } else CompanionCommands.execute(service, request)
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.toString())
                        .put("cmd", request.optString("cmd")).put("apiVersion", 1)
                        .put("requestId", request.optString("requestId", ""))
                }
                response.put("payloadBytes", payload.size)
                val json = response.toString().toByteArray(Charsets.UTF_8)
                output.writeInt(json.size)
                output.write(json)
                output.write(payload)
                output.flush()
            }
        } catch (e: Exception) {
            if (!closed) Log.d("BaasSocket", "Client disconnected: $e")
        } finally {
            try { descriptor.close() } finally {
                clients.remove(descriptor)
                slots.release()
                Log.d("BaasSocket", "Released client active=${clients.size}")
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        try { listener.close() } catch (_: IOException) { }
        for (client in clients) try { client.close() } catch (_: IOException) { }
    }
}
