package com.bluebank.blueangel.ui.sensors

import android.os.Bundle
import android.view.View
import android.widget.EditText
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.sel.UserSettings
import com.bluebank.blueangel.databinding.FragmentSensorSettingsBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class SensorSettingsFragment : Fragment(R.layout.fragment_sensor_settings) {

    private val viewModel: SensorSettingsViewModel by viewModels()
    private var loaded = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentSensorSettingsBinding.bind(view)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    binding.save.isEnabled = !state.loading
                    binding.status.text = state.message.orEmpty()
                    val settings = state.settings
                    if (settings != null && !loaded) {
                        fill(binding, settings)
                        loaded = true
                    }
                }
            }
        }

        binding.save.setOnClickListener {
            val current = viewModel.uiState.value.settings ?: UserSettings()
            viewModel.save(
                current.copy(
                    capSampleRate = read(binding.capSampleRate, current.capSampleRate),
                    capScanPeriod = read(binding.capScanPeriod, current.capScanPeriod),
                    accSampleRate = read(binding.accSampleRate, current.accSampleRate),
                    gyroSampleRate = read(binding.gyroSampleRate, current.gyroSampleRate),
                    sls1SampleRateGear = read(binding.sls1SampleRate, current.sls1SampleRateGear).coerceIn(0, 4),
                    sls2SampleRateGear = read(binding.sls2SampleRate, current.sls2SampleRateGear).coerceIn(0, 4),
                    sls1Atime = read(binding.sls1Atime, current.sls1Atime).coerceIn(0, 255),
                    sls1Astep = read(binding.sls1Astep, current.sls1Astep).coerceIn(0, 65535),
                    sls2Atime = read(binding.sls2Atime, current.sls2Atime).coerceIn(0, 255),
                    sls2Astep = read(binding.sls2Astep, current.sls2Astep).coerceIn(0, 65535),
                    uvGain = read(binding.uvGain, current.uvGain).coerceIn(0, 15),
                    uvConversionTime = read(binding.uvConversion, current.uvConversionTime).coerceIn(0, 15),
                    uvSampleRateGear = read(binding.uvSampleRate, current.uvSampleRateGear).coerceIn(0, 4),
                )
            )
        }
    }

    private fun fill(binding: FragmentSensorSettingsBinding, settings: UserSettings) {
        binding.capSampleRate.setText(settings.capSampleRate.toString())
        binding.capScanPeriod.setText(settings.capScanPeriod.toString())
        binding.accSampleRate.setText(settings.accSampleRate.toString())
        binding.gyroSampleRate.setText(settings.gyroSampleRate.toString())
        binding.sls1SampleRate.setText(settings.sls1SampleRateGear.toString())
        binding.sls2SampleRate.setText(settings.sls2SampleRateGear.toString())
        binding.sls1Atime.setText(settings.sls1Atime.toString())
        binding.sls1Astep.setText(settings.sls1Astep.toString())
        binding.sls2Atime.setText(settings.sls2Atime.toString())
        binding.sls2Astep.setText(settings.sls2Astep.toString())
        binding.uvGain.setText(settings.uvGain.toString())
        binding.uvConversion.setText(settings.uvConversionTime.toString())
        binding.uvSampleRate.setText(settings.uvSampleRateGear.toString())
    }

    private fun read(field: EditText, fallback: Int): Int =
        field.text.toString().toIntOrNull() ?: fallback
}
