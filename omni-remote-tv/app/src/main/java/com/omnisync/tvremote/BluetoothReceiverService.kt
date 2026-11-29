package com.omnisync.tvremote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class BluetoothReceiverService : Service() {
    companion object {
        const val ACTION_STATUS = "com.omnisync.tvremote.BLUETOOTH_STATUS"
        private const val CHANNEL_ID = "omni_remote_bluetooth"
        private const val NOTIFICATION_ID = 712
        private const val SERVICE_NAME = "OmniRemote TV"
        private val SERVICE_UUID: UUID = UUID.fromString("6f6d6e69-7265-6d6f-7465-74762d303031")
        private val ALLOWED_ACTIONS = setOf(
            "up", "down", "left", "right", "select", "back", "home",
            "volume_up", "volume_down", "mute", "power_menu"
        )
    }

    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var activeSocket: BluetoothSocket? = null
    private var acceptThread: Thread? = null
    private var wifiReceiver: WifiReceiverServer? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        if (running.compareAndSet(false, true)) {
            acceptThread = Thread({ acceptLoop() }, "OmniRemote-Bluetooth-Server").apply {
                isDaemon = true
                start()
            }
        }
        if (wifiReceiver == null) {
            wifiReceiver = WifiReceiverServer(this) { status, code ->
                val event = Intent(ACTION_STATUS).setPackage(packageName)
                    .putExtra("status", status)
                    .putExtra("wifi_code", code)
                sendBroadcast(event)
                updateNotification(status)
            }
            wifiReceiver?.start()
        }
        return START_STICKY
    }

    private fun acceptLoop() {
        while (running.get()) {
            try {
                val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                if (adapter == null) {
                    publishStatus("Bluetooth is not available on this TV")
                    Thread.sleep(4000)
                    continue
                }
                if (!adapter.isEnabled) {
                    publishStatus("Bluetooth is turned off. Enable it in TV settings.")
                    Thread.sleep(4000)
                    continue
                }

                publishStatus("Waiting for a paired phone over Bluetooth")
                serverSocket = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID)
                val socket = serverSocket?.accept() ?: continue
                activeSocket = socket
                val remoteName = try { socket.remoteDevice.name ?: "Paired phone" } catch (_: SecurityException) { "Paired phone" }
                publishStatus("Bluetooth connected", remoteName)
                updateNotification("Connected to $remoteName")
                handleClient(socket)
            } catch (_: SecurityException) {
                publishStatus("Bluetooth permission was denied")
                try { Thread.sleep(3000) } catch (_: InterruptedException) { break }
            } catch (_: Exception) {
                if (running.get()) {
                    publishStatus("Bluetooth disconnected. Waiting for the phone…")
                    updateNotification("Waiting for a Bluetooth phone")
                    try { Thread.sleep(1200) } catch (_: InterruptedException) { break }
                }
            } finally {
                try { activeSocket?.close() } catch (_: Exception) {}
                activeSocket = null
                try { serverSocket?.close() } catch (_: Exception) {}
                serverSocket = null
            }
        }
    }

    private fun handleClient(socket: BluetoothSocket) {
        val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
        while (running.get() && socket.isConnected) {
            val line = reader.readLine() ?: break
            if (line.length > 4096) {
                writeResponse(writer, JSONObject().put("type", "error").put("message", "Command is too large"))
                continue
            }
            val request = try { JSONObject(line) } catch (_: Exception) {
                writeResponse(writer, JSONObject().put("type", "error").put("message", "Invalid JSON command"))
                continue
            }
            if (request.optString("type") != "control") {
                writeResponse(writer, JSONObject().put("type", "error").put("message", "Unsupported message type"))
                continue
            }

            val action = request.optString("action")
            if (action !in ALLOWED_ACTIONS) {
                writeResponse(writer, JSONObject()
                    .put("type", "command_result")
                    .put("id", request.optString("id"))
                    .put("action", action)
                    .put("success", false)
                    .put("reason", "unsupported_action"))
                continue
            }

            val result = RemoteAccessibilityService.execute(this, action)
            writeResponse(writer, JSONObject()
                .put("type", "command_result")
                .put("id", request.optString("id"))
                .put("action", action)
                .put("success", result.success)
                .put("reason", result.reason))
        }
    }

    private fun writeResponse(writer: BufferedWriter, message: JSONObject) {
        synchronized(writer) {
            writer.write(message.toString())
            writer.newLine()
            writer.flush()
        }
    }

    private fun publishStatus(status: String, device: String? = null) {
        val intent = Intent(ACTION_STATUS).setPackage(packageName).putExtra("status", status)
        if (!device.isNullOrBlank()) intent.putExtra("device", device)
        sendBroadcast(intent)
        updateNotification(status)
    }

    private fun startAsForeground() {
        val notification = buildNotification("Bluetooth + Wi-Fi receivers starting")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "OmniRemote Bluetooth receiver", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Keeps the paired phone receiver active"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(line: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("OmniRemote TV")
            .setContentText(line)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification(line: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(line))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running.set(false)
        wifiReceiver?.stop()
        wifiReceiver = null
        try { activeSocket?.close() } catch (_: Exception) {}
        try { serverSocket?.close() } catch (_: Exception) {}
        acceptThread?.interrupt()
        super.onDestroy()
    }
}
