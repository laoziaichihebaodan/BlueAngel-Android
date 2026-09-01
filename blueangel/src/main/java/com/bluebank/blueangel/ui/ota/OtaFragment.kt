package com.bluebank.blueangel.ui.ota

import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bluebank.blueangel.R
import com.bluebank.blueangel.databinding.FragmentOtaBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class OtaFragment : Fragment(R.layout.fragment_ota) {

    private val viewModel: OtaViewModel by viewModels()

    private val filePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            val name = it.lastPathSegment ?: "firmware.bin"
            viewModel.selectFirmware(it, name)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentOtaBinding.bind(view)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        OtaViewModel.OtaState.Idle -> {
                            binding.status.text = "空闲"
                            binding.progressBar.progress = 0
                        }
                        is OtaViewModel.OtaState.Uploading -> {
                            binding.status.text = "上传中 ${state.progress}%"
                            binding.progressBar.progress = state.progress
                        }
                        is OtaViewModel.OtaState.Paused -> {
                            binding.status.text = "已暂停 ${state.progress}%"
                            binding.progressBar.progress = state.progress
                        }
                        OtaViewModel.OtaState.Testing -> binding.status.text = "验证固件中…"
                        OtaViewModel.OtaState.Confirming -> binding.status.text = "确认固件中…"
                        OtaViewModel.OtaState.Resetting -> binding.status.text = "设备重启中…"
                        OtaViewModel.OtaState.Success -> {
                            binding.status.text = "升级成功 ✓"
                            binding.progressBar.progress = 100
                        }
                        is OtaViewModel.OtaState.Failed -> binding.status.text = state.error
                    }

                    val active = state is OtaViewModel.OtaState.Uploading ||
                        state is OtaViewModel.OtaState.Paused ||
                        state == OtaViewModel.OtaState.Testing ||
                        state == OtaViewModel.OtaState.Confirming ||
                        state == OtaViewModel.OtaState.Resetting
                    binding.startOta.isEnabled = !active
                    binding.pauseResume.isEnabled = active
                    binding.cancelOta.isEnabled = active
                    binding.selectFile.isEnabled = !active
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.selectedFile.collect { name ->
                    binding.selectedFile.text = name ?: "未选择固件"
                }
            }
        }

        binding.selectFile.setOnClickListener { filePicker.launch(arrayOf("*/*")) }
        binding.startOta.setOnClickListener { viewModel.startOta() }
        binding.pauseResume.setOnClickListener { viewModel.pauseResume() }
        binding.cancelOta.setOnClickListener { viewModel.cancel() }
    }
}
