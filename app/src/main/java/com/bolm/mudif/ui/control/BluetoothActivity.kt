package com.bolm.mudif.ui.control

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.bolm.mudif.R
import com.bolm.mudif.ui.MudifActivity
import com.bolm.mudif.ui.MudifDialog

/**
 * Real native Bluetooth menu opened from the guest shell tray.
 * The guest has no Android radio: its tray button writes a request
 * file and ViewerOverlay opens this card over the viewer.
 *
 * Real operations only: adapter state, bonded devices, discovery,
 * pairing (createBond), A2DP/headset profile connect attempts, and
 * BLE GATT connect. Android does not expose a generic classic
 * connect for every profile to regular apps; when a profile proxy
 * refuses, the row says so and the system-settings button remains
 * the honest route instead of a fake "connected" state.
 */
class BluetoothActivity : MudifActivity() {
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var scanButton: Button
    private val found = LinkedHashMap<String, BluetoothDevice>()
    private var gatt: BluetoothGatt? = null
    private var scanning = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refresh()
        }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? =
                        if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(
                                BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                    if (device != null) {
                        try { found[device.address] = device } catch (_: SecurityException) { }
                        refreshList()
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> {
                    scanning = true
                    scanButton.text = "جار البحث عن الأجهزة..."
                    status.text = "ابحث قربك، واضغط أي جهاز للاقتران أو الاتصال"
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    scanning = false
                    scanButton.text = "بحث عن أجهزة جديدة"
                    refreshList()
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED,
                BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED,
                BluetoothAdapter.ACTION_STATE_CHANGED -> refresh()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
        window.setGravity(Gravity.CENTER)
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.attributes = window.attributes.apply { dimAmount = 0.45f }
        setFinishOnTouchOutside(true)

        val cairo = ResourcesCompat.getFont(this, R.font.cairo)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(Color.WHITE)
            }
            alpha = 0f
            scaleX = 0.96f
            scaleY = 0.96f
            translationY = dp(18).toFloat()
        }
        val title = TextView(this).apply {
            text = "البلوتوث"
            textSize = 22f
            typeface = cairo
            setTextColor(0xFF1E1B3A.toInt())
        }
        status = TextView(this).apply {
            textSize = 14f
            typeface = cairo
            setTextColor(0xFF475569.toInt())
            setPadding(0, dp(4), 0, dp(10))
        }
        scanButton = Button(this).apply {
            text = "بحث عن أجهزة جديدة"
            typeface = cairo
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xFF593BFE.toInt())
            }
            setOnClickListener { startScan() }
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            addView(list)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(300))
        }
        val settings = Button(this).apply {
            text = "إعدادات بلوتوث النظام"
            typeface = cairo
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
        }
        val close = Button(this).apply {
            text = "إغلاق"
            typeface = cairo
            setOnClickListener { finish() }
        }
        root.addView(title)
        root.addView(status)
        root.addView(scanButton)
        root.addView(scroll)
        root.addView(settings)
        root.addView(close)
        setContentView(root)
        root.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(220).start()

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        if (!hasPermissions()) requestPermissions() else refresh()
    }

    override fun onDestroy() {
        try { adapter()?.cancelDiscovery() } catch (_: Exception) { }
        try { unregisterReceiver(receiver) } catch (_: Exception) { }
        try { gatt?.close() } catch (_: Exception) { }
        super.onDestroy()
    }

    private fun adapter(): BluetoothAdapter? =
        (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun neededPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasPermissions(): Boolean = neededPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private var rationaleShowing = false

    /** Arabic rationale BEFORE the system permission dialog:
     *  what it is for, what happens without it, and a real choice
     *  to decline. The system request fires only on Continue.
     *  Pre-API-31 the scan permission IS location, so the text
     *  says so honestly instead of hiding it behind "Bluetooth". */
    private fun requestPermissions() {
        status.text = "خاص إذن البلوتوث باش نبحث ونقترن بالأجهزة الحقيقية"
        if (rationaleShowing) return
        rationaleShowing = true
        // Posted: onCreate calls this before the window is
        // attached; showing a dialog then can BadToken-crash.
        window.decorView.post {
            if (isFinishing || isDestroyed) { rationaleShowing = false; return@post }
            MudifDialog.info(
                this,
                getString(R.string.perm_bt_title),
                getString(
                    if (Build.VERSION.SDK_INT >= 31) R.string.perm_bt_body
                    else R.string.perm_bt_location_body
                ),
                getString(R.string.perm_continue),
                onPositive = {
                    rationaleShowing = false
                    permissionLauncher.launch(neededPermissions())
                },
                negative = getString(R.string.cancel),
                onNegative = { rationaleShowing = false; refresh() }
            ).setOnCancelListener { rationaleShowing = false; refresh() }
        }
    }

    private fun refresh() {
        if (!hasPermissions()) {
            status.text = "خاص إذن البلوتوث باش نبحث ونقترن بالأجهزة الحقيقية"
            scanButton.text = "منح الإذن"
            scanButton.setOnClickListener { requestPermissions() }
            list.removeAllViews()
            return
        }
        scanButton.setOnClickListener { startScan() }
        val adapter = adapter()
        if (adapter == null) {
            status.text = "هاد الجهاز ما فيهش بلوتوث"
            scanButton.isEnabled = false
            return
        }
        val enabled = try { adapter.isEnabled } catch (_: SecurityException) { false }
        if (!enabled) {
            status.text = "البلوتوث مطفي"
            scanButton.text = "تشغيل البلوتوث"
            scanButton.setOnClickListener {
                startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
            list.removeAllViews()
            return
        }
        if (!scanning) scanButton.text = "بحث عن أجهزة جديدة"
        status.text = "الأجهزة المقترنة والمكتشفة، اضغط للاتصال"
        refreshList()
    }

    private fun refreshList() {
        if (!hasPermissions()) return
        list.removeAllViews()
        val devices = LinkedHashMap<String, BluetoothDevice>()
        try {
            adapter()?.bondedDevices?.forEach { devices[it.address] = it }
        } catch (_: SecurityException) { }
        found.values.forEach { try { devices[it.address] = it } catch (_: SecurityException) { } }
        if (devices.isEmpty()) {
            list.addView(rowText("لا توجد أجهزة بعد، اضغط بحث"))
            return
        }
        val cairo = ResourcesCompat.getFont(this, R.font.cairo)
        for (device in devices.values) {
            val name = try { device.name } catch (_: SecurityException) { null }
                ?: "جهاز بلوتوث"
            val address = try { device.address } catch (_: SecurityException) { "" }
            val bond = try { device.bondState } catch (_: SecurityException) { BluetoothDevice.BOND_NONE }
            val state = when (bond) {
                BluetoothDevice.BOND_BONDED -> "مقترن، اضغط للاتصال"
                BluetoothDevice.BOND_BONDING -> "جار الاقتران..."
                else -> "جديد، اضغط للاقتران"
            }
            val button = Button(this).apply {
                text = "$name\n$state • $address"
                typeface = cairo
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFF1E1B3A.toInt())
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(0xFFF1F0FA.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(4), 0, dp(4)) }
                setOnClickListener { connectOrPair(device) }
            }
            list.addView(button)
        }
    }

    private fun rowText(text: String): TextView = TextView(this).apply {
        this.text = text
        typeface = ResourcesCompat.getFont(this@BluetoothActivity, R.font.cairo)
        setTextColor(0xFF475569.toInt())
        setPadding(dp(8), dp(16), dp(8), dp(16))
    }

    private fun startScan() {
        if (!hasPermissions()) {
            requestPermissions()
            return
        }
        val adapter = adapter() ?: return
        try {
            if (!adapter.isEnabled) {
                startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                return
            }
            if (adapter.isDiscovering) adapter.cancelDiscovery()
            found.clear()
            val started = adapter.startDiscovery()
            status.text = if (started) {
                "جار البحث عن الأجهزة القريبة..."
            } else {
                "ما قدرش يبدا البحث، جرب إعدادات النظام"
            }
        } catch (_: SecurityException) {
            requestPermissions()
        }
    }

    private fun connectOrPair(device: BluetoothDevice) {
        if (!hasPermissions()) {
            requestPermissions()
            return
        }
        try {
            adapter()?.cancelDiscovery()
            when (device.bondState) {
                BluetoothDevice.BOND_NONE -> {
                    status.text = "جار الاقتران، أكد الرمز إلا ظهر"
                    val started = device.createBond()
                    if (!started) toast("ما بداش الاقتران، جرب إعدادات النظام")
                }
                BluetoothDevice.BOND_BONDING ->
                    status.text = "الاقتران جار، صبر شوية"
                else -> connectBonded(device)
            }
        } catch (_: SecurityException) {
            requestPermissions()
        }
    }

    private fun connectBonded(device: BluetoothDevice) {
        status.text = "جار محاولة الاتصال الحقيقي..."
        var answered = false
        val profiles = intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)
        for (profile in profiles) {
            try {
                adapter()?.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                        try {
                            val state = proxy.getConnectionState(device)
                            if (state == BluetoothProfile.STATE_CONNECTED) {
                                if (!answered) {
                                    answered = true
                                    status.text = "متصل فعلا"
                                }
                                return
                            }
                            val method = proxy.javaClass.getMethod(
                                "connect", BluetoothDevice::class.java)
                            val ok = method.invoke(proxy, device) as? Boolean ?: false
                            if (ok && !answered) {
                                answered = true
                                status.text = "طلب الاتصال تقبل، كيتصل دابا"
                            }
                        } catch (_: Exception) {
                            // Hidden profile connect can be refused by
                            // Android; BLE below and system settings
                            // remain real routes, never a fake state.
                        } finally {
                            try { adapter()?.closeProfileProxy(profileId, proxy) }
                            catch (_: Exception) { }
                        }
                    }
                    override fun onServiceDisconnected(profileId: Int) { }
                }, profile)
            } catch (_: Exception) { }
        }
        // BLE devices connect through GATT, a public real route.
        try {
            gatt?.close()
            gatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(
                    gatt: BluetoothGatt, statusCode: Int, newState: Int
                ) {
                    runOnUiThread {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            status.text = "متصل فعلا عبر BLE"
                        }
                    }
                }
            })
        } catch (_: Exception) { }
        status.postDelayed({
            if (!answered) {
                status.text = "إلا ما اتصلش، اضغط إعدادات بلوتوث النظام وكمل من تما"
            }
        }, 2500)
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()
}
