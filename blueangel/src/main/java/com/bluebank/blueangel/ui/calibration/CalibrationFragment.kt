package com.bluebank.blueangel.ui.calibration

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.sel.SensorType
import com.bluebank.blueangel.databinding.FragmentCalibrationBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
class CalibrationFragment : Fragment(R.layout.fragment_calibration) {

    private val viewModel: CalibrationViewModel by viewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentCalibrationBinding.bind(view)
        val dateFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    binding.status.text = state.message.orEmpty()
                    val busy = state.busySensor != null
                    binding.calibrateCap.isEnabled = !busy
                    binding.calibrateImu.isEnabled = !busy
                    binding.calibrateSls1.isEnabled = !busy
                    binding.calibrateSls2.isEnabled = !busy
                    binding.calibrateUv.isEnabled = !busy

                    updateButton(binding.calibrateCap, SensorType.CAP, "校准 CAP（佩戴检测）", state, dateFormat)
                    updateButton(binding.calibrateImu, SensorType.IMU, "校准 IMU", state, dateFormat)
                    updateButton(binding.calibrateSls1, SensorType.SLS1, "校准 SLS1", state, dateFormat)
                    updateButton(binding.calibrateSls2, SensorType.SLS2, "校准 SLS2", state, dateFormat)
                    updateButton(binding.calibrateUv, SensorType.UV, "校准 UV", state, dateFormat)
                }
            }
        }

        binding.calibrateCap.setOnClickListener { viewModel.calibrate(SensorType.CAP) }
        binding.calibrateImu.setOnClickListener { viewModel.calibrate(SensorType.IMU) }
        binding.calibrateSls1.setOnClickListener { viewModel.calibrate(SensorType.SLS1) }
        binding.calibrateSls2.setOnClickListener { viewModel.calibrate(SensorType.SLS2) }
        binding.calibrateUv.setOnClickListener { viewModel.calibrate(SensorType.UV) }
        binding.refreshStatus.setOnClickListener { viewModel.refresh() }
    }

    private fun updateButton(
        button: android.widget.Button,
        sensor: SensorType,
        title: String,
        state: CalibrationViewModel.UiState,
        dateFormat: SimpleDateFormat,
    ) {
        val status = state.statuses[sensor]
        button.text = when {
            state.busySensor == sensor -> "$title（校准中…）"
            status?.calibrated == true ->
                "$title（已校准 ${dateFormat.format(Date(status.lastCalibrationTs * 1000))}）"
            else -> title
        }
    }
}
