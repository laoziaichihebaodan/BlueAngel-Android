package com.bluebank.blueangel.ui.scanner

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.databinding.ActivityScannerBinding
import com.bluebank.blueangel.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Launcher screen: pick the glasses to work with. Bluetooth permission and
 * the Bluetooth-off case are states of this screen rather than separate
 * steps, and the glasses used last time are one tap away.
 */
@AndroidEntryPoint
class ScannerActivity : AppCompatActivity() {

    private val viewModel: ScannerViewModel by viewModels()

    private lateinit var binding: ActivityScannerBinding
    private lateinit var adapter: DeviceListAdapter
    private var mainLaunched = false
    private var permissionRequestedOnce = false

    private val systemStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateAccess()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRequestedOnce = true
        updateAccess()
    }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { updateAccess() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val side = (16 * resources.displayMetrics.density).toInt()
            view.setPadding(side + bars.left, bars.top, side + bars.right, bars.bottom)
            insets
        }

        adapter = DeviceListAdapter {
            if (viewModel.connectionState.value != ConnectionManager.State.CONNECTING) {
                viewModel.connect(it)
            }
        }
        binding.deviceList.layoutManager = LinearLayoutManager(this)
        binding.deviceList.adapter = adapter

        binding.rescanButton.setOnClickListener {
            viewModel.stopScan()
            viewModel.startScan()
        }
        binding.lastDeviceButton.setOnClickListener { viewModel.connectLast() }
        binding.cancelConnectButton.setOnClickListener {
            viewModel.cancelConnect()
            viewModel.startScan()
        }

        observeViewModel()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            }
        }
        ContextCompat.registerReceiver(
            this, systemStateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        updateAccess()
    }

    override fun onStop() {
        try {
            unregisterReceiver(systemStateReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was not registered.
        }
        viewModel.stopScan()
        super.onStop()
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(viewModel.devices, viewModel.scanning, viewModel.scanError) {
                            devices, scanning, error ->
                        adapter.submitList(devices)
                        binding.scanProgress.isVisible = scanning
                        binding.emptyText.isVisible = devices.isEmpty()
                        binding.emptyText.text = when {
                            error != null -> "扫描失败：$error"
                            scanning -> "正在寻找眼镜…\n请确认眼镜已开机并在手机附近"
                            else -> "没有发现眼镜\n点击“重新扫描”再试一次"
                        }
                    }.collect {}
                }
                launch {
                    combine(
                        viewModel.connectionState,
                        viewModel.target,
                        viewModel.lastError,
                    ) { state, target, error ->
                        renderConnection(state, target, error)
                    }.collect {}
                }
            }
        }
    }

    private fun renderConnection(
        state: ConnectionManager.State,
        target: ConnectionManager.Target?,
        error: String?,
    ) {
        if (state == ConnectionManager.State.READY) {
            openMain()
            return
        }
        val connecting = state == ConnectionManager.State.CONNECTING
        val label = target?.name ?: target?.address ?: "眼镜"

        binding.connectingCard.isVisible = connecting
        binding.connectingText.text = "正在连接 $label…"
        binding.deviceList.alpha = if (connecting) 0.4f else 1f
        binding.deviceList.suppressLayout(connecting)
        binding.rescanButton.isEnabled = !connecting

        binding.lastDeviceCard.isVisible = target != null && !connecting
        binding.lastDeviceName.text = label
        binding.subtitle.text = when {
            connecting -> "首次连接时系统可能会请求配对"
            error != null -> "连接失败：$error"
            else -> "选择附近的 BlueAngel 眼镜"
        }
    }

    /** Show the permission / Bluetooth / Location card, or start scanning when all are fine. */
    private fun updateAccess() {
        if (mainLaunched) return
        val hasPermissions = hasBlePermissions()
        val bluetoothOn = hasPermissions && isBluetoothOn()
        val locationOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || isLocationEnabled()
        val usable = hasPermissions && bluetoothOn && locationOk

        binding.permissionCard.isVisible = !usable
        binding.scanContainer.isVisible = usable
        if (!hasPermissions) {
            val permanentlyDenied = permissionRequestedOnce && requiredBlePermissions().any { p ->
                ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(this, p)
            }
            binding.permissionTitle.text = "需要蓝牙权限"
            binding.permissionText.text = if (permanentlyDenied) {
                "蓝牙权限已被拒绝，请在系统设置中手动授予权限后返回。"
            } else {
                "应用通过蓝牙查找并连接眼镜，用于读取设备信息、获取数据和升级固件。"
            }
            binding.permissionButton.text = if (permanentlyDenied) "前往设置" else "授予权限"
            binding.permissionButton.setOnClickListener {
                if (permanentlyDenied) {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null),
                        )
                    )
                } else {
                    permissionLauncher.launch(requiredBlePermissions())
                }
            }
        } else if (!bluetoothOn) {
            binding.permissionTitle.text = "蓝牙已关闭"
            binding.permissionText.text = "请开启手机蓝牙后继续。"
            binding.permissionButton.text = "开启蓝牙"
            binding.permissionButton.setOnClickListener {
                enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
        } else if (!locationOk) {
            binding.permissionTitle.text = "位置服务已关闭"
            binding.permissionText.text = "当前系统版本需要开启定位服务才能扫描附近蓝牙设备。"
            binding.permissionButton.text = "开启定位"
            binding.permissionButton.setOnClickListener {
                startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
        }

        if (!usable) {
            viewModel.stopScan()
        } else if (viewModel.connectionState.value == ConnectionManager.State.DISCONNECTED) {
            viewModel.startScan()
        }
    }

    private fun isLocationEnabled(): Boolean {
        val manager = getSystemService(LocationManager::class.java) ?: return false
        return LocationManagerCompat.isLocationEnabled(manager)
    }

    private fun hasBlePermissions(): Boolean = requiredBlePermissions().all { permission ->
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requiredBlePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun isBluetoothOn(): Boolean =
        getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private fun openMain() {
        if (mainLaunched) return
        mainLaunched = true
        viewModel.stopScan()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
