package com.omnisync.tvremote

import android.app.Service
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class WifiReceiverServer(
    private val service: Service,
    private val onStatus: (String, String?) -> Unit
) {
    companion object {
        const val PORT = 39871
        private const val SERVICE_TYPE = "_omniremote._tcp."
        private const val PREFS = "omni_wifi_pairings"
    }

    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var clientSocket: Socket? = null
    @Volatile private var registrationListener: NsdManager.RegistrationListener? = null
    @Volatile private var pairingCode: String = ""
    private var serverThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        pairingCode = newPairingCode()
        serverThread = Thread({ acceptLoop() }, "OmniRemote-WiFi-Receiver").apply {
            isDaemon = true
            start()
        }
    }

    private fun acceptLoop() {
        while (running.get()) {
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress("0.0.0.0", PORT), 4)
                serverSocket = server
                registerNetworkService()
                onStatus("Wi-Fi receiver ready · port $PORT", pairingCode)

                while (running.get()) {
                    val socket = server.accept()
                    socket.tcpNoDelay = true
                    socket.keepAlive = true
                    clientSocket = socket
                    try {
                        handleClient(socket)
                    } finally {
                        try { socket.close() } catch (_: Exception) {}
                        if (clientSocket === socket) clientSocket = null
                        if (running.get()) onStatus("Wi-Fi receiver ready · waiting for phone", pairingCode)
                    }
                }
            } catch (error: Exception) {
                if (running.get()) {
                    onStatus("Wi-Fi receiver restarting: ${error.message ?: "network unavailable"}", pairingCode)
                    try { Thread.sleep(1500) } catch (_: InterruptedException) { break }
                }
            } finally {
                unregisterNetworkService()
                try { clientSocket?.close() } catch (_: Exception) {}
                clientSocket = null
                try { serverSocket?.close() } catch (_: Exception) {}
                serverSocket = null
            }
        }
    }

    private fun registerNetworkService() {
        try {
            val manager = service.getSystemService(Context.NSD_SERVICE) as NsdManager
            val uniqueName = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("service_name", null) ?: run {
                val suffix = UUID.randomUUID().toString().replace("-", "").take(6)
                val name = "OmniRemote-${Build.MODEL.replace(Regex("[^A-Za-z0-9-]"), "").take(18)}-$suffix"
                service.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("service_name", name).apply()
                name
            }

            val info = NsdServiceInfo().apply {
                serviceName = uniqueName
                serviceType = SERVICE_TYPE
                port = PORT
                setAttribute("protocol", "omni-remote-v1")
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    onStatus("Wi-Fi discovery registration failed ($errorCode). Use manual IP.", pairingCode)
                }
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    onStatus("Wi-Fi ready · ${serviceInfo.serviceName}", pairingCode)
                }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    onStatus("Wi-Fi discovery stopped with error $errorCode", pairingCode)
                }
            }
            registrationListener = listener
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (error: Exception) {
            onStatus("Wi-Fi listening · device discovery unavailable; use manual IP", pairingCode)
        }
    }

    private fun unregisterNetworkService() {
        val listener = registrationListener ?: return
        registrationListener = null
        try {
            val manager = service.getSystemService(Context.NSD_SERVICE) as NsdManager
            manager.unregisterService(listener)
        } catch (_: Exception) {}
    }

    private fun handleClient(socket: Socket) {
        socket.soTimeout = 15_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
        val firstLine = reader.readLine() ?: return
        if (firstLine.length > 4096) {
            writeResponse(writer, JSONObject().put("type", "error").put("message", "Handshake too large"))
            return
        }
        val hello = try { JSONObject(firstLine) } catch (_: Exception) {
            writeResponse(writer, JSONObject().put("type", "error").put("message", "Invalid handshake"))
            return
        }
        if (hello.optString("type") != "wifi_hello" || !authenticatePhone(hello)) {
            writeResponse(writer, JSONObject().put("type", "pair_failed").put("message", "Pairing code is incorrect or phone authentication failed."))
            return
        }

        socket.soTimeout = 0
        writeResponse(writer, JSONObject().put("type", "connected").put("transport", "wifi"))
        onStatus("Wi-Fi phone connected", hello.optString("phoneName", "Android phone"))

        while (running.get() && socket.isConnected) {
            val line = reader.readLine() ?: break
            if (line.length > 4096) {
                writeResponse(writer, JSONObject().put("type", "error").put("message", "Command too large"))
                continue
            }
            val request = try { JSONObject(line) } catch (_: Exception) {
                writeResponse(writer, JSONObject().put("type", "error").put("message", "Invalid JSON"))
                continue
            }
            if (request.optString("type") != "control") continue
            val action = request.optString("action")
            val allowed = setOf("up", "down", "left", "right", "select", "back", "home", "volume_up", "volume_down", "mute", "power_menu")
            val result = if (action in allowed) RemoteAccessibilityService.execute(service, action)
                else ActionResult(false, "unsupported_action")
            writeResponse(writer, JSONObject()
                .put("type", "command_result")
                .put("id", request.optString("id"))
                .put("action", action)
                .put("success", result.success)
                .put("reason", result.reason))
        }
    }

    private fun authenticatePhone(hello: JSONObject): Boolean {
        val remoteId = hello.optString("remoteId")
        val token = hello.optString("remoteToken")
        if (!remoteId.matches(Regex("[A-Za-z0-9_-]{12,80}")) || token.length !in 32..160) return false

        val prefs = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "phone_${remoteId}"
        val submittedHash = sha256(token)
        val savedHash = prefs.getString(key, null)
        if (savedHash != null) return constantTimeEquals(savedHash, submittedHash)

        if (hello.optString("pairingCode") != pairingCode) return false
        prefs.edit().putString(key, submittedHash).apply()
        return true
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var result = 0
        for (i in a.indices) result = result or (a[i].code xor b[i].code)
        return result == 0
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun newPairingCode(): String {
        val value = SecureRandom().nextInt(1_000_000)
        return value.toString().padStart(6, '0')
    }

    private fun writeResponse(writer: BufferedWriter, message: JSONObject) {
        synchronized(writer) {
            writer.write(message.toString())
            writer.newLine()
            writer.flush()
        }
    }

    fun stop() {
        running.set(false)
        try { clientSocket?.close() } catch (_: Exception) {}
        try { serverSocket?.close() } catch (_: Exception) {}
        unregisterNetworkService()
        serverThread?.interrupt()
        serverThread = null
    }
}
