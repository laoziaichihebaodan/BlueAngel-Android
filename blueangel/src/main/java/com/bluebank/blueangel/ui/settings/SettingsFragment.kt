package com.bluebank.blueangel.ui.settings

import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.sel.UserSettings
import com.bluebank.blueangel.databinding.FragmentSettingsBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class SettingsFragment : Fragment(R.layout.fragment_settings) {

    private val viewModel: SettingsViewModel by viewModels()
    private var settingsLoaded = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentSettingsBinding.bind(view)

        val intervals = UserSettings.SYNC_INTERVALS_MIN
        binding.syncInterval.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            intervals.map { "$it 分钟" },
        )

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    binding.notificationsEnabled.isChecked = state.notificationsEnabled
                    binding.save.isEnabled = !state.loading
                    binding.eraseSettings.isEnabled = !state.loading
                    binding.status.text = state.message.orEmpty()

                    val settings = state.settings
                    if (!settingsLoaded && settings != null) {
                        val index = intervals.indexOf(settings.bleSyncIntervalMin)
                            .coerceAtLeast(0)
                        binding.syncInterval.setSelection(index)
                        settingsLoaded = true
                    }
                }
            }
        }

        binding.notificationsEnabled.setOnCheckedChangeListener { _, checked ->
            viewModel.setNotificationsEnabled(checked)
        }
        binding.save.setOnClickListener {
            viewModel.saveSyncInterval(intervals[binding.syncInterval.selectedItemPosition])
        }
        binding.sensorSettingsButton.setOnClickListener {
            findNavController().navigate(R.id.sensorSettingsFragment)
        }
        binding.eraseSettings.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("恢复默认设置")
                .setMessage("将清除设备端用户设置，确认继续？")
                .setPositiveButton("恢复") { _, _ -> viewModel.eraseSettings() }
                .setNegativeButton("取消", null)
                .show()
        }
    }
}
