package com.bluebank.blueangel.ui.scanner

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bluebank.blueangel.data.preferences.AppPreferences
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.databinding.ActivityScannerBinding
import com.bluebank.blueangel.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Launcher screen. Intro, BLE permission, Bluetooth-off state and scanning are
 * all UI states of this single Activity, exactly to keep onboarding simple.
 */
@AndroidEntryPoint
class ScannerActivity : AppCompatActivity() {

    @Inject lateinit var preferences: AppPreferences

    private val viewModel: ScannerViewModel by viewModels()

    private lateinit var binding: ActivityScannerBinding
    private lateinit var adapter: DeviceListAdapter
    private var mainLaunched = false
    private var scanRequested = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { updateUi() }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { updateUi() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = DeviceListAdapter { discovered ->
            viewModel.stopScan()
            binding.status.text = "正在连接 ${discovered.name ?: discovered.device.address}…"
            viewModel.connect(discovered.device)
        }
        binding.deviceList.layoutManager = LinearLayoutManager(this)
        binding.deviceList.adapter = adapter

        binding.startButton.setOnClickListener {
            preferences.introSeen = true
            updateUi()
        }
        binding.grantPermissionsButton.setOnClickListener { requestBlePermissions() }
        binding.enableBluetoothButton.setOnClickListener {
            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }
        binding.swipeRefresh.setOnRefreshListener {
            viewModel.stopScan()
            viewModel.startScan()
            binding.swipeRefresh.isRefreshing = false
        }
        binding.connectMockButton.setOnClickListener {
            binding.status.text = "正在连接模拟设备…"
            viewModel.connectMock()
        }

        observeViewModel()
        updateUi()
    }

    override fun onStop() {
        viewModel.stopScan()
        scanRequested = false
        super.onStop()
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.devices.collect { devices ->
                    adapter.submitList(devices)
                    binding.scanStatus.text = if (devices.isEmpty()) {
                        "正在扫描 BlueAngel 设备…"
                    } else {
                        "发现 ${devices.size} 台设备，点击连接"
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.scanning.collect { scanning ->
                    //binding.swipeRefresh.isRefreshing = scanning
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.connectionState.collect { state ->
                    binding.status.text = when (state) {
                        ConnectionManager.State.DISCONNECTED -> "未连接"
                        ConnectionManager.State.CONNECTING -> "正在连接…"
                        ConnectionManager.State.BONDING -> "正在配对，请留意系统弹窗…"
                        ConnectionManager.State.READY -> "连接成功"
                    }
                    if (state == ConnectionManager.State.READY) openMain()
                }
            }
        }
    }

    private fun updateUi() {
        if (mainLaunched) return

        val introDone = preferences.introSeen
        val hasPermissions = hasBlePermissions()
        val bluetoothOn = isBluetoothOn()

        binding.introContainer.visibility = if (!introDone) View.VISIBLE else View.GONE
        binding.permissionContainer.visibility =
            if (introDone && (!hasPermissions || !bluetoothOn)) View.VISIBLE else View.GONE
        binding.scanContainer.visibility =
            if (introDone && hasPermissions && bluetoothOn) View.VISIBLE else View.GONE

        binding.grantPermissionsButton.visibility =
            if (!hasPermissions) View.VISIBLE else View.GONE
        binding.enableBluetoothButton.visibility =
            if (hasPermissions && !bluetoothOn) View.VISIBLE else View.GONE
        binding.permissionStatus.text = when {
            !hasPermissions && !bluetoothOn -> "需要授予蓝牙权限，并开启系统蓝牙。"
            !hasPermissions -> "需要授予蓝牙扫描和连接权限。"
            !bluetoothOn -> "系统蓝牙当前已关闭。"
            else -> ""
        }

        if (introDone && hasPermissions && bluetoothOn && !scanRequested) {
            scanRequested = true
            viewModel.startScan()
        }
    }

    private fun requestBlePermissions() {
        permissionLauncher.launch(requiredBlePermissions())
    }

    private fun hasBlePermissions(): Boolean = requiredBlePermissions().all { permission ->
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requiredBlePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun isBluetoothOn(): Boolean {
        val manager = getSystemService(BluetoothManager::class.java)
        return manager?.adapter?.isEnabled == true
    }

    private fun openMain() {
        if (mainLaunched) return
        mainLaunched = true
        viewModel.stopScan()
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}

