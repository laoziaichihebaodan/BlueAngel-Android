package com.bluebank.blueangel.ui.log

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bluebank.blueangel.R
import com.bluebank.blueangel.data.db.LogEntryEntity
import com.bluebank.blueangel.databinding.FragmentLogBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class LogFragment : Fragment(R.layout.fragment_log) {

    private val viewModel: LogViewModel by viewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentLogBinding.bind(view)
        val adapter = LogAdapter()
        binding.logList.layoutManager = LinearLayoutManager(requireContext())
        binding.logList.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.logs.collect { adapter.submitList(it) }
            }
        }

        binding.filterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: R.id.filter_all
            viewModel.setCategory(
                when (id) {
                    R.id.filter_sync -> LogEntryEntity.Category.SYNC
                    R.id.filter_error -> LogEntryEntity.Category.ERROR
                    R.id.filter_ota -> LogEntryEntity.Category.OTA
                    R.id.filter_alert -> LogEntryEntity.Category.DEVICE_ALERT
                    R.id.filter_connection -> LogEntryEntity.Category.CONNECTION
                    else -> null
                }
            )
        }
        binding.clearLogs.setOnClickListener { viewModel.clear() }
    }
}
