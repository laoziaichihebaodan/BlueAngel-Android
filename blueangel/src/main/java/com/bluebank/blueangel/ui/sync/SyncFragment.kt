package com.bluebank.blueangel.ui.sync

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.databinding.FragmentSyncBinding
import com.bluebank.blueangel.error.ErrorMessageMapper
import com.bluebank.blueangel.sync.SyncManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
class SyncFragment : Fragment(R.layout.fragment_sync) {

    private val viewModel: SyncViewModel by viewModels()
    private var connected = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentSyncBinding.bind(view)
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.syncState.collect { state ->
                    when (state) {
                        SyncManager.SyncState.Idle -> {
                            binding.status.text = "空闲"
                            binding.detail.text = "可以手动同步，或等待后台自动同步"
                            binding.progress.visibility = View.GONE
                            binding.syncNow.isEnabled = connected
                        }
                        is SyncManager.SyncState.Running -> {
                            binding.status.text = "正在同步 ${state.sensor.name}"
                            binding.detail.text = "当前传感器 ${state.fetched} 条，本次累计 ${state.totalSoFar} 条"
                            binding.progress.visibility = View.VISIBLE
                            binding.syncNow.isEnabled = false
                        }
                        is SyncManager.SyncState.Success -> {
                            binding.status.text = "同步完成"
                            binding.detail.text = "本次共同步 ${state.totalRecords} 条记录"
                            binding.progress.visibility = View.GONE
                            binding.syncNow.isEnabled = connected
                        }
                        is SyncManager.SyncState.Failed -> {
                            binding.status.text = "同步失败"
                            binding.detail.text = ErrorMessageMapper.from(state.error)
                            binding.progress.visibility = View.GONE
                            binding.syncNow.isEnabled = connected
                        }
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.lastSuccessfulSyncAt.collect { timestamp ->
                    binding.lastSync.text = if (timestamp > 0) {
                        "上次同步：${timeFormat.format(Date(timestamp))}"
                    } else {
                        "上次同步：-"
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.connectionState.collect { state ->
                    connected = state == ConnectionManager.State.READY
                    binding.syncNow.isEnabled = connected &&
                        viewModel.syncState.value !is SyncManager.SyncState.Running
                }
            }
        }

        binding.syncNow.setOnClickListener { viewModel.syncNow() }
    }
}
