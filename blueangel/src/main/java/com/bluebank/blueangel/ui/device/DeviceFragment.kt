package com.bluebank.blueangel.ui.device

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.databinding.FragmentDeviceBinding
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.ui.scanner.ScannerActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/** Dashboard: device info and entry points to every BlueAngel feature. */
@AndroidEntryPoint
class DeviceFragment : Fragment(R.layout.fragment_device) {

    private val viewModel: DeviceViewModel by viewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentDeviceBinding.bind(view)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    binding.fwVersion.text = "固件: ${state.firmwareVersion}"
                    binding.hwVersion.text = "硬件: ${state.hardwareVersion}"
                    binding.serial.text = "序列号: ${state.serialNumber}"
                    binding.battery.text = if (state.batteryPercent >= 0) {
                        "电量: ${state.batteryPercent}%"
                    } else {
                        "电量: -"
                    }
                    binding.deviceTime.text = "设备时间: ${state.deviceTime}"
                    binding.syncTimeButton.isEnabled = !state.syncingTime
                    binding.syncTimeButton.text = if (state.syncingTime) "同步中..." else "同步时间"
                    
                    state.error?.let { binding.connectionState.text = it }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.connectionState.collect { state ->
                    binding.connectionState.text = when (state) {
                        ConnectionManager.State.READY -> "已连接"
                        ConnectionManager.State.CONNECTING -> "正在连接"
                        ConnectionManager.State.DISCONNECTED -> "已断开"
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.activeOperation.collect { operation ->
                    val busy = operation != OperationCoordinator.Operation.NONE
                    binding.syncButton.isEnabled = !busy
                    binding.sensorSettingsButton.isEnabled = !busy
                    binding.calibrationButton.isEnabled = !busy
                    binding.otaButton.isEnabled = !busy
                }
            }
        }

        binding.syncTimeButton.setOnClickListener { viewModel.syncTime() }
        binding.syncButton.setOnClickListener { findNavController().navigate(R.id.syncFragment) }
        binding.sensorSettingsButton.setOnClickListener { findNavController().navigate(R.id.sensorSettingsFragment) }
        binding.calibrationButton.setOnClickListener { findNavController().navigate(R.id.calibrationFragment) }
        binding.otaButton.setOnClickListener { findNavController().navigate(R.id.otaFragment) }
        binding.logButton.setOnClickListener { findNavController().navigate(R.id.logFragment) }
        binding.simulateUvButton.setOnClickListener { viewModel.simulateUvRecord() }
        binding.simulateErrorButton.setOnClickListener { viewModel.simulateWearEvent() }
        binding.disconnectButton.setOnClickListener {
            viewModel.disconnect()
            startActivity(Intent(requireContext(), ScannerActivity::class.java))
            requireActivity().finish()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }
}
