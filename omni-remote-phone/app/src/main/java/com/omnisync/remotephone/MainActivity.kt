package com.omnisync.remotephone

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    companion object {
        private val SERVICE_UUID: UUID = UUID.fromString("6f6d6e69-7265-6d6f-7465-74762d303031")
        private const val REQUEST_CONNECT_PERMISSION = 301
        private const val REQUEST_ENABLE_BLUETOOTH = 302
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val reading = AtomicBoolean(false)
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var writer: BufferedWriter? = null
    private lateinit var statusText: TextView
    private lateinit var pairedList: LinearLayout
    private lateinit var remotePanel: LinearLayout
    private lateinit var connectButton: Button
    private var selectedDevice: BluetoothDevice? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 9, 13)
        window.navigationBarColor = Color.rgb(8, 9, 13)
        buildScreen()
        requestBluetoothPermissionThenRefresh()
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.rgb(8, 9, 13)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(18))
        }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(text("OMNISYNC SYSTEMS", 9, Color.rgb(255, 74, 91), true))
        root.addView(text("OMNI REMOTE", 23, Color.WHITE, true), margin(top = 4))
        root.addView(text("BLUETOOTH PHONE CONTROLLER", 9, Color.rgb(142, 149, 164), true), margin(top = 3))

        statusText = text("Checking Bluetooth…", 12, Color.rgb(98, 222, 165), true)
        root.addView(statusText, margin(top = 13))

        val pairButton = button("PAIR TV IN BLUETOOTH SETTINGS", false)
        pairButton.setOnClickListener {
            if (!hasConnectPermission()) {
                requestBluetoothPermissionThenRefresh()
            } else {
                @Suppress("DEPRECATION")
                startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
            }
        }
        root.addView(pairButton, margin(top = 10))

        root.addView(text("PAIRED DEVICES", 9, Color.rgb(142, 149, 164), true), margin(top = 15))
        pairedList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(pairedList, margin(top = 6))

        connectButton = button("DISCONNECT", true)
        connectButton.visibility = android.view.View.GONE
        connectButton.setOnClickListener { disconnect("Disconnected by user") }
        root.addView(connectButton, margin(top = 8))

        remotePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(17, 19, 26), Color.rgb(48, 52, 64), 14)
            setPadding(dp(12), dp(13), dp(12), dp(14))
            visibility = android.view.View.GONE
        }
        root.addView(remotePanel, margin(top = 16))
        buildRemote(remotePanel)

        root.addView(text(
            "The Bluetooth connection stays open while this screen is in use. This mode is for nearby control; it does not need internet or a WebSocket server.",
            10, Color.rgb(105, 113, 128), false
        ), margin(top = 16))
    }

    private fun buildRemote(panel: LinearLayout) {
        panel.addView(text("REMOTE CONTROL", 9, Color.rgb(255, 74, 91), true))
        val dpad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        fun navRow(left: String?, center: String?, right: String?) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
            if (left != null) row.addView(navButton(left))
            else row.addView(spacer())
            if (center != null) row.addView(navButton(center))
            else row.addView(spacer())
            if (right != null) row.addView(navButton(right))
            else row.addView(spacer())
            dpad.addView(row)
        }
        navRow(null, "up", null)
        navRow("left", "select", "right")
        navRow(null, "down", null)
        panel.addView(dpad, margin(top = 10))

        val row1 = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf("back", "home", "power_menu", "mute").forEach { action ->
            row1.addView(functionButton(action), LinearLayout.LayoutParams(0, dp(58), 1f).apply {
                setMargins(dp(3), dp(5), dp(3), dp(5))
            })
        }
        panel.addView(row1, margin(top = 8))

        val row2 = LinearLayout(this).apply { gravity = Gravity.CENTER }
        row2.addView(functionButton("volume_down", "VOL −"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(3), 0, dp(4), 0) })
        row2.addView(functionButton("volume_up", "VOL +"), LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(4), 0, dp(3), 0) })
        panel.addView(row2, margin(top = 5))
    }

    private fun navButton(action: String): Button {
        val label = when (action) {
            "up" -> "⌃"
            "down" -> "⌄"
            "left" -> "‹"
            "right" -> "›"
            else -> "●"
        }
        val button = button(label, true, 25)
        button.layoutParams = LinearLayout.LayoutParams(dp(72), dp(58)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        button.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    sendAction(action)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        if (action == "select") {
            button.textSize = 15f
            button.text = "SELECT"
        }
        return button
    }

    private fun spacer(): TextView = TextView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(80), dp(1))
    }

    private fun functionButton(action: String, overrideLabel: String? = null): Button {
        val label = overrideLabel ?: when (action) {
            "back" -> "↶\nBACK"
            "home" -> "⌂\nHOME"
            "power_menu" -> "⏻\nPOWER"
            "mute" -> "◖\nMUTE"
            else -> action.uppercase()
        }
        val button = button(label, false, 10)
        button.setOnClickListener { sendAction(action) }
        return button
    }

    private fun button(label: String, primary: Boolean, size: Int = 11): Button = Button(this).apply {
        text = label
        textSize = size.toFloat()
        letterSpacing = 0.02f
        setTextColor(Color.WHITE)
        background = rounded(
            if (primary) Color.rgb(37, 40, 51) else Color.rgb(30, 33, 43),
            if (primary) Color.rgb(174, 48, 62) else Color.rgb(63, 69, 84),
            11
        )
        isAllCaps = false
        minHeight = dp(44)
        setPadding(dp(4), dp(3), dp(4), dp(3))
    }

    private fun rounded(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun requestBluetoothPermissionThenRefresh() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_CONNECT_PERMISSION)
        } else {
            refreshPairedDevices()
        }
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun adapter(): BluetoothAdapter? =
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private fun refreshPairedDevices() {
        if (!hasConnectPermission()) return
        val bluetooth = adapter()
        if (bluetooth == null) {
            statusText.text = "This phone does not have Bluetooth hardware"
            return
        }
        if (!bluetooth.isEnabled) {
            statusText.text = "Bluetooth is turned off"
            val enable = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            @Suppress("DEPRECATION")
            startActivityForResult(enable, REQUEST_ENABLE_BLUETOOTH)
            return
        }

        pairedList.removeAllViews()
        val devices = try { bluetooth.bondedDevices.toList().sortedBy { it.name ?: it.address } }
        catch (_: SecurityException) { emptyList() }

        if (devices.isEmpty()) {
            statusText.text = "No paired Bluetooth devices. Pair the TV first."
            pairedList.addView(text("Pair your TV using the button above. The TV should be made discoverable from its OmniRemote app.", 11, Color.rgb(143, 151, 166), false))
            return
        }

        statusText.text = if (socket?.isConnected == true) "Bluetooth connected" else "Choose your paired TV"
        devices.forEach { device ->
            val label = try { device.name ?: "Bluetooth device" } catch (_: SecurityException) { "Bluetooth device" }
            val item = button("$label  ·  CONNECT", false, 11)
            item.gravity = Gravity.CENTER_VERTICAL
            item.setOnClickListener { selectedDevice = device; connectTo(device) }
            pairedList.addView(item, margin(top = 5))
        }
    }

    private fun connectTo(device: BluetoothDevice) {
        if (!hasConnectPermission()) {
            requestBluetoothPermissionThenRefresh()
            return
        }
        disconnectSocketOnly()
        statusText.text = "Connecting to TV over Bluetooth…"
        Thread({
            try {
                val candidate = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
                candidate.connect()
                socket = candidate
                writer = BufferedWriter(OutputStreamWriter(candidate.outputStream, Charsets.UTF_8))
                reading.set(true)
                mainHandler.post {
                    val name = try { device.name ?: "TV" } catch (_: SecurityException) { "TV" }
                    statusText.text = "Connected to $name  ·  LOCAL BLUETOOTH"
                    remotePanel.visibility = android.view.View.VISIBLE
                    connectButton.visibility = android.view.View.VISIBLE
                    pairedList.visibility = android.view.View.GONE
                }
                readResponses(candidate)
            } catch (error: Exception) {
                disconnectSocketOnly()
                mainHandler.post {
                    statusText.text = "Connection failed. Pair with the TV in Bluetooth Settings and retry."
                    remotePanel.visibility = android.view.View.GONE
                    pairedList.visibility = android.view.View.VISIBLE
                }
            }
        }, "OmniRemote-Bluetooth-Connect").start()
    }

    private fun readResponses(candidate: BluetoothSocket) {
        try {
            val reader = BufferedReader(InputStreamReader(candidate.inputStream, Charsets.UTF_8))
            while (reading.get() && candidate.isConnected) {
                val line = reader.readLine() ?: break
                val response = try { JSONObject(line) } catch (_: Exception) { continue }
                if (response.optString("type") == "command_result" && !response.optBoolean("success")) {
                    val reason = response.optString("reason")
                    mainHandler.post {
                        statusText.text = when (reason) {
                            "dpad_requires_android_13" -> "This TV OS does not expose D-pad actions to this receiver"
                            "accessibility_service_disabled" -> "Enable OmniRemote TV under Accessibility on the TV"
                            else -> "TV rejected the command: $reason"
                        }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            if (socket === candidate) {
                disconnectSocketOnly()
                mainHandler.post {
                    statusText.text = "Bluetooth connection closed. Select the TV to reconnect."
                    remotePanel.visibility = android.view.View.GONE
                    connectButton.visibility = android.view.View.GONE
                    pairedList.visibility = android.view.View.VISIBLE
                }
            }
        }
    }

    private fun sendAction(action: String) {
        val currentWriter = writer
        if (socket?.isConnected != true || currentWriter == null) {
            statusText.text = "Connect to the TV first"
            return
        }
        Thread({
            try {
                synchronized(currentWriter) {
                    currentWriter.write(JSONObject()
                        .put("type", "control")
                        .put("id", java.util.UUID.randomUUID().toString())
                        .put("action", action)
                        .toString())
                    currentWriter.newLine()
                    currentWriter.flush()
                }
            } catch (_: Exception) {
                mainHandler.post { statusText.text = "Bluetooth connection lost. Reconnect to the TV." }
            }
        }, "OmniRemote-Bluetooth-Send").start()
    }

    private fun disconnect(message: String) {
        disconnectSocketOnly()
        statusText.text = message
        connectButton.visibility = android.view.View.GONE
        remotePanel.visibility = android.view.View.GONE
        pairedList.visibility = android.view.View.VISIBLE
        refreshPairedDevices()
    }

    private fun disconnectSocketOnly() {
        reading.set(false)
        try { writer?.close() } catch (_: Exception) {}
        writer = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CONNECT_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) refreshPairedDevices()
            else statusText.text = "Nearby devices permission is required for Bluetooth control"
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_ENABLE_BLUETOOTH && resultCode == RESULT_OK) refreshPairedDevices()
    }

    override fun onResume() {
        super.onResume()
        if (::statusText.isInitialized && hasConnectPermission()) refreshPairedDevices()
    }

    override fun onDestroy() {
        disconnectSocketOnly()
        super.onDestroy()
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(dp(2).toFloat(), 1f)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun margin(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
}
