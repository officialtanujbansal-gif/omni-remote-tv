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
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    companion object {
        private val SERVICE_UUID: UUID = UUID.fromString("6f6d6e69-7265-6d6f-7465-74762d303031")
        private const val WIFI_SERVICE_TYPE = "_omniremote._tcp."
        private const val WIFI_PORT = 39871
        private const val REQUEST_CONNECT_PERMISSION = 301
        private const val REQUEST_ENABLE_BLUETOOTH = 302
    }

    private enum class Mode { BLUETOOTH, WIFI }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val reading = AtomicBoolean(false)
    private val wifiTargets = linkedMapOf<String, WifiTarget>()
    @Volatile private var bluetoothSocket: BluetoothSocket? = null
    @Volatile private var wifiSocket: Socket? = null
    @Volatile private var activeWriter: BufferedWriter? = null
    @Volatile private var activeReader: BufferedReader? = null
    @Volatile private var activeMode: Mode? = null
    @Volatile private var isDiscovering = false

    private lateinit var statusText: TextView
    private lateinit var pairedList: LinearLayout
    private lateinit var wifiList: LinearLayout
    private lateinit var wifiPanel: LinearLayout
    private lateinit var bluetoothPanel: LinearLayout
    private lateinit var remotePanel: LinearLayout
    private lateinit var connectButton: Button
    private lateinit var bluetoothModeButton: Button
    private lateinit var wifiModeButton: Button
    private lateinit var pairingCodeInput: EditText
    private lateinit var manualIpInput: EditText

    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var mode = Mode.BLUETOOTH

    private data class WifiTarget(val name: String, val host: String, val port: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 9, 13)
        window.navigationBarColor = Color.rgb(8, 9, 13)
        buildScreen()
        val savedMode = getPreferences(Context.MODE_PRIVATE).getString("connection_mode", "BLUETOOTH")
        selectMode(if (savedMode == "WIFI") Mode.WIFI else Mode.BLUETOOTH)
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
        root.addView(text("PHONE SENDER  /  TV RECEIVER", 9, Color.rgb(142, 149, 164), true), margin(top = 3))

        statusText = text("Choose how to connect to your TV", 12, Color.rgb(98, 222, 165), true)
        root.addView(statusText, margin(top = 13))

        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        bluetoothModeButton = button("BLUETOOTH", true)
        wifiModeButton = button("WI-FI SYNC", false)
        modeRow.addView(bluetoothModeButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(0, 0, dp(5), 0) })
        modeRow.addView(wifiModeButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(5), 0, 0, 0) })
        root.addView(modeRow, margin(top = 10))
        bluetoothModeButton.setOnClickListener { selectMode(Mode.BLUETOOTH) }
        wifiModeButton.setOnClickListener { selectMode(Mode.WIFI) }

        bluetoothPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pairButton = button("PAIR TV IN BLUETOOTH SETTINGS", false)
        pairButton.setOnClickListener {
            if (!hasConnectPermission()) requestBluetoothPermissionThenRefresh()
            else {
                @Suppress("DEPRECATION")
                startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
            }
        }
        bluetoothPanel.addView(pairButton, margin(top = 10))
        bluetoothPanel.addView(text("PAIRED TVs", 9, Color.rgb(142, 149, 164), true), margin(top = 15))
        pairedList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bluetoothPanel.addView(pairedList, margin(top = 6))
        root.addView(bluetoothPanel, margin(top = 4))

        wifiPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        wifiPanel.addView(text("WI-FI SYNC · SAME NETWORK", 9, Color.rgb(142, 149, 164), true), margin(top = 12))
        wifiPanel.addView(text("Connect the phone and TV to the same router. Select a discovered TV or enter its local IP address.", 10, Color.rgb(137, 145, 161), false), margin(top = 5))
        val pairCodeLabel = text("TV PAIRING CODE · FIRST CONNECTION ONLY", 9, Color.rgb(255, 198, 105), true)
        wifiPanel.addView(pairCodeLabel, margin(top = 13))
        pairingCodeInput = EditText(this).apply {
            setSingleLine(true)
            textSize = 17f
            letterSpacing = 0.28f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(105, 113, 128))
            hint = "Enter 6-digit code shown on TV"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(17, 19, 26), Color.rgb(65, 70, 85), 10)
        }
        wifiPanel.addView(pairingCodeInput, margin(top = 7))

        val wifiScanRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scanButton = button("FIND TVs ON WI-FI", true)
        scanButton.setOnClickListener { startWifiDiscovery(true) }
        wifiScanRow.addView(scanButton, LinearLayout.LayoutParams(0, dp(45), 1f))
        wifiPanel.addView(wifiScanRow, margin(top = 9))
        wifiList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wifiPanel.addView(wifiList, margin(top = 7))

        wifiPanel.addView(text("OR CONNECT BY IP ADDRESS", 9, Color.rgb(142, 149, 164), true), margin(top = 15))
        val manualRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        manualIpInput = EditText(this).apply {
            setSingleLine(true)
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(105, 113, 128))
            hint = "TV IP e.g. 192.168.1.40"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = rounded(Color.rgb(17, 19, 26), Color.rgb(65, 70, 85), 10)
        }
        val manualButton = button("CONNECT", true)
        manualButton.setOnClickListener {
            val host = manualIpInput.text.toString().trim()
            if (host.isBlank()) statusText.text = "Enter the TV's local IP address"
            else connectWifi(host, WIFI_PORT, "TV at $host")
        }
        manualRow.addView(manualIpInput, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(0, 0, dp(7), 0) })
        manualRow.addView(manualButton, LinearLayout.LayoutParams(dp(100), dp(46)))
        wifiPanel.addView(manualRow, margin(top = 7))
        root.addView(wifiPanel, margin(top = 4))

        connectButton = button("DISCONNECT", false)
        connectButton.visibility = View.GONE
        connectButton.setOnClickListener {
            disconnectTransport("Disconnected by user")
            if (mode == Mode.BLUETOOTH) refreshPairedDevices() else startWifiDiscovery(false)
        }
        root.addView(connectButton, margin(top = 10))

        remotePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(17, 19, 26), Color.rgb(48, 52, 64), 14)
            setPadding(dp(12), dp(13), dp(12), dp(14))
            visibility = View.GONE
        }
        root.addView(remotePanel, margin(top = 16))
        buildRemote(remotePanel)

        root.addView(text(
            "TV is always the receiver. The phone is the sender. Choose Bluetooth for nearby control or Wi-Fi Sync when both devices are on the same local network.",
            10, Color.rgb(105, 113, 128), false
        ), margin(top = 16))
    }

    private fun selectMode(newMode: Mode) {
        if (mode == newMode && (::bluetoothPanel.isInitialized)) {
            if (newMode == Mode.BLUETOOTH) refreshPairedDevices()
            else if (!isDiscovering) startWifiDiscovery(false)
            return
        }
        disconnectTransport("Switching connection mode…")
        stopWifiDiscovery()
        mode = newMode
        getPreferences(Context.MODE_PRIVATE).edit().putString("connection_mode", newMode.name).apply()
        val bluetoothSelected = newMode == Mode.BLUETOOTH
        bluetoothPanel.visibility = if (bluetoothSelected) View.VISIBLE else View.GONE
        wifiPanel.visibility = if (bluetoothSelected) View.GONE else View.VISIBLE
        bluetoothModeButton.background = rounded(
            if (bluetoothSelected) Color.rgb(174, 17, 39) else Color.rgb(30, 33, 43),
            if (bluetoothSelected) Color.rgb(255, 73, 91) else Color.rgb(63, 69, 84), 10
        )
        wifiModeButton.background = rounded(
            if (!bluetoothSelected) Color.rgb(174, 17, 39) else Color.rgb(30, 33, 43),
            if (!bluetoothSelected) Color.rgb(255, 73, 91) else Color.rgb(63, 69, 84), 10
        )
        bluetoothModeButton.setTextColor(Color.WHITE)
        wifiModeButton.setTextColor(Color.WHITE)
        connectButton.visibility = View.GONE
        remotePanel.visibility = View.GONE
        if (bluetoothSelected) {
            statusText.text = "Bluetooth mode · choose a paired TV"
            requestBluetoothPermissionThenRefresh()
        } else {
            statusText.text = "Wi-Fi mode · searching for TVs on this network"
            startWifiDiscovery(true)
        }
    }

    private fun buildRemote(panel: LinearLayout) {
        panel.addView(text("REMOTE CONTROL", 9, Color.rgb(255, 74, 91), true))
        val dpad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        fun navRow(left: String?, center: String?, right: String?) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
            if (left != null) row.addView(navButton(left)) else row.addView(spacer())
            if (center != null) row.addView(navButton(center)) else row.addView(spacer())
            if (right != null) row.addView(navButton(right)) else row.addView(spacer())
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
                MotionEvent.ACTION_DOWN -> { sendAction(action); true }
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
        return button(label, false, 10).apply { setOnClickListener { sendAction(action) } }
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

    private fun remoteIdentity(): Pair<String, String> {
        val prefs = getPreferences(Context.MODE_PRIVATE)
        var id = prefs.getString("remote_id", null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString("remote_id", id).apply()
        }
        var token = prefs.getString("remote_token", null)
        if (token.isNullOrBlank()) {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            prefs.edit().putString("remote_token", token).apply()
        }
        return Pair(id, token)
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
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST_ENABLE_BLUETOOTH)
            return
        }

        pairedList.removeAllViews()
        val devices = try { bluetooth.bondedDevices.toList().sortedBy { it.name ?: it.address } }
        catch (_: SecurityException) { emptyList() }

        if (devices.isEmpty()) {
            statusText.text = "No paired TVs. Pair the TV in Bluetooth Settings first."
            pairedList.addView(text("Start the receiver on the TV, make it discoverable, then pair with it in Android Bluetooth Settings.", 11, Color.rgb(143, 151, 166), false))
            return
        }
        if (activeWriter == null) statusText.text = "Bluetooth mode · choose your paired TV"
        devices.forEach { device ->
            val label = try { device.name ?: "Bluetooth device" } catch (_: SecurityException) { "Bluetooth device" }
            val item = button("$label  ·  CONNECT", false, 11)
            item.gravity = Gravity.CENTER_VERTICAL
            item.setOnClickListener { connectBluetooth(device) }
            pairedList.addView(item, margin(top = 5))
        }
    }

    private fun connectBluetooth(device: BluetoothDevice) {
        if (!hasConnectPermission()) {
            requestBluetoothPermissionThenRefresh()
            return
        }
        disconnectTransport("Connecting over Bluetooth…")
        stopWifiDiscovery()
        statusText.text = "Connecting to TV over Bluetooth…"
        ioExecutor.execute {
            try {
                val candidate = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
                candidate.connect()
                val reader = BufferedReader(InputStreamReader(candidate.inputStream, Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(candidate.outputStream, Charsets.UTF_8))
                bluetoothSocket = candidate
                onConnected(Mode.BLUETOOTH, reader, writer, candidate, null, device.name ?: "TV")
            } catch (error: Exception) {
                mainHandler.post {
                    statusText.text = "Bluetooth connection failed: ${error.message ?: "pairing failed"}. Check TV receiver and pairing."
                    bluetoothPanel.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun startWifiDiscovery(showStatus: Boolean) {
        if (mode != Mode.WIFI || isDiscovering) return
        stopWifiDiscovery()
        wifiTargets.clear()
        wifiList.removeAllViews()
        if (showStatus) statusText.text = "Searching this Wi-Fi network for OmniRemote TVs…"

        try {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (multicastLock == null) {
                multicastLock = wifiManager.createMulticastLock("OmniRemote-Nsd").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } else if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
            val manager = getSystemService(Context.NSD_SERVICE) as NsdManager
            nsdManager = manager
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {
                    isDiscovering = true
                }
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!serviceInfo.serviceType.contains("_omniremote._tcp")) return
                    try {
                        manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                mainHandler.post { statusText.text = "Could not resolve TV. Try manual IP." }
                            }
                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                val host = resolved.host?.hostAddress ?: return
                                val target = WifiTarget(resolved.serviceName, host, resolved.port)
                                mainHandler.post { addWifiTarget(target) }
                            }
                        })
                    } catch (_: Exception) {
                    }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    mainHandler.post { removeWifiTarget(serviceInfo.serviceName) }
                }
                override fun onDiscoveryStopped(serviceType: String) {
                    isDiscovering = false
                }
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    isDiscovering = false
                    try { manager.stopServiceDiscovery(this) } catch (_: Exception) {}
                    mainHandler.post { statusText.text = "Wi-Fi discovery failed ($errorCode). Enter TV IP manually." }
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    try { manager.stopServiceDiscovery(this) } catch (_: Exception) {}
                    isDiscovering = false
                }
            }
            discoveryListener = listener
            manager.discoverServices(WIFI_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (error: Exception) {
            statusText.text = "Wi-Fi discovery unavailable: ${error.message ?: "permission or network issue"}. Use manual IP."
        }
    }

    private fun addWifiTarget(target: WifiTarget) {
        if (wifiTargets.containsKey(target.name)) return
        wifiTargets[target.name] = target
        val item = button("${target.name}  ·  CONNECT", false, 11)
        item.gravity = Gravity.CENTER_VERTICAL
        item.setOnClickListener { connectWifi(target.host, target.port, target.name) }
        wifiList.addView(item, margin(top = 5))
        statusText.text = "Found ${wifiTargets.size} OmniRemote TV device(s)"
    }

    private fun removeWifiTarget(name: String) {
        wifiTargets.remove(name)
        wifiList.removeAllViews()
        wifiTargets.values.forEach { target ->
            val item = button("${target.name}  ·  CONNECT", false, 11)
            item.gravity = Gravity.CENTER_VERTICAL
            item.setOnClickListener { connectWifi(target.host, target.port, target.name) }
            wifiList.addView(item, margin(top = 5))
        }
    }

    private fun connectWifi(host: String, port: Int, displayName: String) {
        val enteredPairingCode = pairingCodeInput.text.toString().trim()
        disconnectTransport("Connecting over Wi-Fi…")
        stopWifiDiscovery()
        statusText.text = "Connecting to $displayName at $host:$port…"
        ioExecutor.execute {
            var candidate: Socket? = null
            try {
                candidate = Socket()
                candidate.tcpNoDelay = true
                candidate.keepAlive = true
                candidate.connect(InetSocketAddress(host, port), 7000)
                candidate.soTimeout = 10000
                val reader = BufferedReader(InputStreamReader(candidate.getInputStream(), Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(candidate.getOutputStream(), Charsets.UTF_8))
                val identity = remoteIdentity()
                val pairKey = "wifi_paired_" + displayName.hashCode()
                val alreadyPaired = getPreferences(Context.MODE_PRIVATE).getBoolean(pairKey, false)
                val code = if (alreadyPaired) "" else enteredPairingCode
                if (!alreadyPaired && code.length != 6) throw IllegalStateException("Enter the six-digit Wi-Fi pairing code displayed on the TV.")
                val hello = JSONObject()
                    .put("type", "wifi_hello")
                    .put("remoteId", identity.first)
                    .put("remoteToken", identity.second)
                    .put("pairingCode", code)
                    .put("phoneName", Build.MANUFACTURER + " " + Build.MODEL)
                writer.write(hello.toString())
                writer.newLine()
                writer.flush()
                val responseLine = reader.readLine() ?: throw IllegalStateException("TV closed the Wi-Fi connection.")
                val response = JSONObject(responseLine)
                if (response.optString("type") != "connected") {
                    throw IllegalStateException(response.optString("message", "Wi-Fi pairing failed. Check the code shown on TV."))
                }
                candidate.soTimeout = 0
                wifiSocket = candidate
                getPreferences(Context.MODE_PRIVATE).edit().putBoolean(pairKey, true).apply()
                mainHandler.post { pairingCodeInput.text.clear() }
                onConnected(Mode.WIFI, reader, writer, null, candidate, displayName)
            } catch (error: Exception) {
                try { candidate?.close() } catch (_: Exception) {}
                mainHandler.post {
                    statusText.text = error.message ?: "Wi-Fi connection failed. Check both devices are on the same network."
                    wifiPanel.visibility = View.VISIBLE
                    if (mode == Mode.WIFI) startWifiDiscovery(false)
                }
            }
        }
    }

    private fun onConnected(
        transport: Mode,
        reader: BufferedReader,
        writer: BufferedWriter,
        bt: BluetoothSocket?,
        wifi: Socket?,
        deviceName: String
    ) {
        activeWriter = writer
        activeReader = reader
        activeMode = transport
        reading.set(true)
        mainHandler.post {
            statusText.text = "CONNECTED · $deviceName · ${transport.name}"
            remotePanel.visibility = View.VISIBLE
            connectButton.visibility = View.VISIBLE
            bluetoothPanel.visibility = View.GONE
            wifiPanel.visibility = View.GONE
        }
        Thread({
            try {
                while (reading.get()) {
                    val line = reader.readLine() ?: break
                    val response = try { JSONObject(line) } catch (_: Exception) { continue }
                    if (response.optString("type") == "command_result" && !response.optBoolean("success")) {
                        val reason = response.optString("reason")
                        mainHandler.post { showCommandError(reason) }
                    } else if (response.optString("type") == "error") {
                        mainHandler.post { statusText.text = response.optString("message", "TV receiver error") }
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (reading.compareAndSet(true, false)) {
                    if (activeWriter === writer) activeWriter = null
                    try { bt?.close() } catch (_: Exception) {}
                    try { wifi?.close() } catch (_: Exception) {}
                    mainHandler.post {
                        remotePanel.visibility = View.GONE
                        connectButton.visibility = View.GONE
                        statusText.text = "Connection lost. Select the TV to reconnect."
                        if (mode == Mode.BLUETOOTH) {
                            bluetoothPanel.visibility = View.VISIBLE
                            refreshPairedDevices()
                        } else {
                            wifiPanel.visibility = View.VISIBLE
                            startWifiDiscovery(false)
                        }
                    }
                }
            }
        }, "OmniRemote-Response-Reader").apply { isDaemon = true; start() }
    }

    private fun showCommandError(reason: String) {
        statusText.text = when (reason) {
            "dpad_requires_android_13" -> "This TV OS does not expose D-pad actions to this receiver"
            "accessibility_service_disabled" -> "Enable OmniRemote TV under Accessibility on the TV"
            else -> "TV rejected command: $reason"
        }
    }

    private fun sendAction(action: String) {
        val writer = activeWriter
        if (writer == null || !reading.get()) {
            statusText.text = "Connect to the TV first"
            return
        }
        ioExecutor.execute {
            try {
                synchronized(writer) {
                    writer.write(JSONObject()
                        .put("type", "control")
                        .put("id", UUID.randomUUID().toString())
                        .put("action", action)
                        .toString())
                    writer.newLine()
                    writer.flush()
                }
            } catch (_: Exception) {
                mainHandler.post { statusText.text = "Connection lost while sending command" }
            }
        }
    }

    private fun disconnectTransport(message: String) {
        reading.set(false)
        activeWriter = null
        activeReader = null
        activeMode = null
        try { bluetoothSocket?.close() } catch (_: Exception) {}
        bluetoothSocket = null
        try { wifiSocket?.close() } catch (_: Exception) {}
        wifiSocket = null
        if (::statusText.isInitialized && message.isNotBlank()) statusText.text = message
        if (::remotePanel.isInitialized) remotePanel.visibility = View.GONE
        if (::connectButton.isInitialized) connectButton.visibility = View.GONE
        if (::bluetoothPanel.isInitialized) bluetoothPanel.visibility = if (mode == Mode.BLUETOOTH) View.VISIBLE else View.GONE
        if (::wifiPanel.isInitialized) wifiPanel.visibility = if (mode == Mode.WIFI) View.VISIBLE else View.GONE
    }

    private fun stopWifiDiscovery() {
        val manager = nsdManager
        val listener = discoveryListener
        if (manager != null && listener != null && isDiscovering) {
            try { manager.stopServiceDiscovery(listener) } catch (_: Exception) {}
        }
        discoveryListener = null
        isDiscovering = false
        try { multicastLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        multicastLock = null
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
        if (!::statusText.isInitialized || activeWriter != null) return
        if (mode == Mode.BLUETOOTH) {
            if (hasConnectPermission()) refreshPairedDevices()
        } else if (!isDiscovering) {
            startWifiDiscovery(false)
        }
    }

    override fun onDestroy() {
        disconnectTransport("")
        stopWifiDiscovery()
        ioExecutor.shutdownNow()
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
