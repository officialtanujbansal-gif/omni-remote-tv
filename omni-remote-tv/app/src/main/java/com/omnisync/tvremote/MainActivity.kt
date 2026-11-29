package com.omnisync.tvremote

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var pairingText: TextView
    private lateinit var capabilityText: TextView
    private lateinit var wifiCodeText: TextView
    private lateinit var startButton: Button

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothReceiverService.ACTION_STATUS) {
                statusText.text = intent.getStringExtra("status") ?: "Bluetooth receiver ready"
                pairingText.text = intent.getStringExtra("device") ?: pairingText.text
                intent.getStringExtra("wifi_code")?.let { wifiCodeText.text = "Wi-Fi pairing code: $it" }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 9, 13)
        window.navigationBarColor = Color.rgb(8, 9, 13)
        buildScreen()
        registerEvents()
        refreshCapabilities()
        requestNotificationPermissionIfNeeded()
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.rgb(8, 9, 13)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(20), dp(28), dp(24))
        }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(text("OMNISYNC SYSTEMS  /  TV RECEIVER", 11, Color.rgb(255, 74, 91), true))
        root.addView(text("OMNI REMOTE TV", 30, Color.WHITE, true), margin(top = 8))
        root.addView(text("DIRECT PHONE-TO-TV CONTROL", 11, Color.rgb(142, 149, 164), true), margin(top = 4))

        statusText = text("Bluetooth receiver is stopped", 15, Color.rgb(98, 222, 165), true)
        root.addView(statusText, margin(top = 25))

        root.addView(text("PAIRING DEVICE", 10, Color.rgb(142, 149, 164), true), margin(top = 22))
        pairingText = text("No phone connected", 21, Color.WHITE, true)
        root.addView(pairingText, margin(top = 5))
        wifiCodeText = text("Wi-Fi pairing code: starting…", 18, Color.rgb(255, 198, 105), true)
        root.addView(wifiCodeText, margin(top = 16))

        startButton = button("START BLUETOOTH + WI-FI RECEIVERS")
        startButton.setOnClickListener { prepareBluetooth() }
        root.addView(startButton, margin(top = 22))

        val accessibilityButton = button("ENABLE REMOTE INPUT")
        accessibilityButton.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        root.addView(accessibilityButton, margin(top = 10))

        capabilityText = text("", 12, Color.rgb(255, 198, 105), false)
        root.addView(capabilityText, margin(top = 18))

        root.addView(text("HOW TO CONNECT", 10, Color.rgb(255, 74, 91), true), margin(top = 25))
        root.addView(text(
            "1. Press Start Receivers. The TV listens on Bluetooth and Wi-Fi together.\n" +
            "2. Bluetooth: allow discoverability, pair once in Android Bluetooth Settings, then select Bluetooth in OmniRemote Phone.\n" +
            "3. Wi-Fi: connect both devices to the same router, select Wi-Fi in OmniRemote Phone, choose this TV, and enter the pairing code shown above once.\n" +
            "4. Change Bluetooth / Wi-Fi mode directly in the phone app.\n" +
            "5. Keep this TV receiver running while using the remote.",
            12, Color.rgb(157, 164, 177), false
        ), margin(top = 8))

        root.addView(text("LOCAL CONNECTION MODES", 10, Color.rgb(255, 74, 91), true), margin(top = 20))
        root.addView(text(
            "Bluetooth works within normal Bluetooth range. Wi-Fi works when the phone and TV are on the same local network. The TV is always the receiver; the phone sends remote commands. This TV receiver uses persistent Bluetooth or TCP connections, not repeated WebSocket connections.",
            11, Color.rgb(118, 126, 141), false
        ), margin(top = 6))
    }

    private fun prepareBluetooth() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        if (permissions.isNotEmpty()) {
            requestPermissions(permissions.toTypedArray(), REQUEST_BLUETOOTH_PERMISSIONS)
            return
        }
        enableBluetoothThenDiscoverable()
    }

    private fun enableBluetoothThenDiscoverable() {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null) {
            startReceiverService()
            statusText.text = "Bluetooth unavailable; Wi-Fi receiver is starting"
            return
        }
        if (!adapter.isEnabled) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST_ENABLE_BLUETOOTH)
            return
        }
        makeDiscoverable()
    }

    @Suppress("DEPRECATION")
    private fun makeDiscoverable() {
        val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
        }
        try {
            startActivityForResult(intent, REQUEST_DISCOVERABLE)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            startReceiverService()
            statusText.text = "Bluetooth settings opened. Make this TV discoverable and pair it with your phone."
        }
    }

    private fun startReceiverService() {
        val intent = Intent(this, BluetoothReceiverService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        statusText.text = "Bluetooth + Wi-Fi receivers starting…"
        startButton.text = "RESTART BLUETOOTH + WI-FI RECEIVERS"
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_ENABLE_BLUETOOTH -> {
                if (resultCode == RESULT_OK) makeDiscoverable()
                else { startReceiverService(); statusText.text = "Bluetooth not enabled; Wi-Fi receiver is still running" }
            }
            REQUEST_DISCOVERABLE -> {
                if (resultCode > 0) startReceiverService()
                else { startReceiverService(); statusText.text = "Bluetooth discoverability declined; Wi-Fi receiver is still running" }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BLUETOOTH_PERMISSIONS) {
            val allGranted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (allGranted) enableBluetoothThenDiscoverable()
            else statusText.text = "Bluetooth permissions are required for the TV receiver"
        }
    }

    private fun refreshCapabilities() {
        val enabled = isAccessibilityEnabled()
        val dpad = Build.VERSION.SDK_INT >= 33
        capabilityText.text = when {
            !enabled && dpad -> "Setup needed: enable OmniRemote TV under Accessibility. Android 13+ D-pad actions are supported."
            !enabled -> "Setup needed: enable OmniRemote TV under Accessibility. This TV OS is older than Android 13; directional input depends on its firmware."
            dpad -> "Accessibility enabled. Android 13+ D-pad navigation is available."
            else -> "Android " + Build.VERSION.RELEASE + " does not expose the newer system-wide D-pad actions."
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val component = ComponentName(this, RemoteAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(component, ignoreCase = true) }
    }

    @Suppress("DEPRECATION")
    private fun registerEvents() {
        val filter = IntentFilter(BluetoothReceiverService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(events, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(events, filter)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::capabilityText.isInitialized) refreshCapabilities()
    }

    override fun onDestroy() {
        try { unregisterReceiver(events) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    private fun button(label: String): Button = Button(this).apply {
        text = label
        textSize = 12f
        letterSpacing = 0.06f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(Color.rgb(174, 17, 39))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.rgb(255, 73, 91))
        }
        isAllCaps = false
        minHeight = dp(48)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun margin(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    companion object {
        private const val REQUEST_BLUETOOTH_PERMISSIONS = 101
        private const val REQUEST_ENABLE_BLUETOOTH = 102
        private const val REQUEST_DISCOVERABLE = 103
        private const val REQUEST_NOTIFICATIONS = 104
    }
}
