package com.bluebank.blueangel.ui.data

import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.databinding.FragmentFcbDataBinding
import com.bluebank.blueangel.dump.FcbDumpManager
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import com.bluebank.blueangel.ui.Tone
import com.bluebank.blueangel.ui.applyTone
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 数据 tab · FCB 数据. Top card = the glasses: how many records are waiting
 * and the one button that fetches them. Below = the phone: what has been
 * collected, with detail and CSV export.
 */
@AndroidEntryPoint
class FcbDataFragment : Fragment(R.layout.fragment_fcb_data) {

    private val viewModel: DataViewModel by activityViewModels()

    private val createCsv = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> uri?.let(viewModel::export) }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentFcbDataBinding.bind(view)

        // Re-entering the FCB tab refreshes the pending count (no auto LOG_COUNT on connect).
        refreshOnShow()

        val adapter = RecordAdapter { entity ->
            RecordDetailSheet.newInstance(entity.id).show(childFragmentManager, "record_detail")
        }
        binding.recordList.layoutManager = LinearLayoutManager(requireContext())
        binding.recordList.adapter = adapter

        binding.advanceSwitch.isChecked = viewModel.advanceCursor.value
        binding.advanceSwitch.setOnCheckedChangeListener { _, isChecked ->
            viewModel.setAdvanceCursor(isChecked)
        }
        binding.refreshCountButton.setOnClickListener { viewModel.refreshPending() }
        binding.collectButton.setOnClickListener {
            viewModel.collect(advanceCursor = binding.advanceSwitch.isChecked)
        }
        binding.cancelButton.setOnClickListener { viewModel.cancel() }
        binding.clearDeviceButton.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("清空眼镜上的全部记录？")
                .setMessage(
                    "眼镜存储中的所有记录都会被擦除，包括还没有获取的，且无法恢复。" +
                        "擦除在眼镜上后台进行，可能需要几分钟，期间无法获取数据或升级固件。"
                )
                .setNegativeButton("取消", null)
                .setPositiveButton("清空眼镜") { _, _ -> viewModel.clearDevice() }
                .show()
        }
        binding.resultText.setOnClickListener { viewModel.dismissResult() }
        binding.exportButton.setOnClickListener {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            createCsv.launch("blueangel_fcb_$stamp.csv")
        }
        binding.clearButton.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("清空本地记录？")
                .setMessage("只删除手机上保存的记录，不影响眼镜。已标记为已读的记录无法再次从眼镜获取，建议先导出 CSV。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空") { _, _ -> viewModel.clearLocal() }
                .show()
        }

        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 首次进入 FCB 页时主动刷新待获取数量；连接时不自动 LOG_COUNT，
                // 避免与实时流互相占用设备（实时流开启期间 LOG_COUNT 返回 BUSY）。
                launch {
                    var wasLive = false
                    viewModel.activeOperation.collect { operation ->
                        val live = operation == Operation.LIVE
                        if (wasLive && !live) viewModel.refreshPending()
                        wasLive = live
                    }
                }
                launch {
                    viewModel.connectionState.collect { connection ->
                        // Refresh when the link becomes ready while this tab is visible.
                        if (connection == ConnectionManager.State.READY &&
                            !isHidden &&
                            viewModel.activeOperation.value != Operation.LIVE
                        ) {
                            viewModel.refreshPending()
                        }
                    }
                }
                launch {
                    combine(
                        viewModel.connectionState,
                        viewModel.pending,
                        viewModel.dumpState,
                        viewModel.activeOperation,
                    ) { connection, pending, state, operation ->
                        renderDevice(binding, connection, pending, state, operation)
                    }.collect {}
                }
                launch {
                    viewModel.records.collect { records ->
                        adapter.submitList(records)
                        binding.emptyText.isVisible = records.isEmpty()
                    }
                }
                launch {
                    combine(
                        viewModel.localCount,
                        viewModel.records,
                        viewModel.exporting,
                    ) { count, shown, exporting ->
                        Triple(count, shown.size, exporting)
                    }.collect { (count, shown, exporting) ->
                        binding.localTitle.text = when {
                            count == 0 -> "本地记录"
                            count > shown -> "本地记录 · $count 条（显示最近 $shown 条）"
                            else -> "本地记录 · $count 条"
                        }
                        binding.exportButton.isEnabled = count > 0 && !exporting
                        binding.exportButton.text = if (exporting) "导出中…" else "导出 CSV"
                        binding.clearButton.isEnabled = count > 0 && !exporting
                    }
                }
                launch {
                    viewModel.messages.collect {
                        Snackbar.make(binding.root, it, Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    /** Called when the FCB sub-tab becomes visible again. */
    fun refreshOnShow() {
        if (!isAdded) return
        viewModel.refreshPending()
    }

    private fun renderDevice(
        binding: FragmentFcbDataBinding,
        connection: ConnectionManager.State,
        pending: FcbDumpManager.Pending,
        state: FcbDumpManager.State,
        operation: Operation,
    ) {
        val connected = connection == ConnectionManager.State.READY
        val running = state is FcbDumpManager.State.Collecting || state is FcbDumpManager.State.Saving
        val liveActive = operation == Operation.LIVE
        val otherBusy = operation != Operation.NONE && operation != Operation.DUMP && operation != Operation.CLEAR

        // Pending count.
        binding.pendingCount.text = when {
            !connected -> "—"
            pending.clearing -> "清空中…"
            pending.count != null -> pending.count.toString()
            pending.loading -> "…"
            else -> "—"
        }
        val hint = when {
            liveActive -> "实时数据流运行中，停止后才能获取或清空 FCB 数据"
            otherBusy -> "${operation.label}，请稍候"
            !connected -> "设备未连接"
            pending.clearing -> "眼镜正在后台擦除存储，可能需要几分钟，完成后会自动刷新"
            pending.error != null -> "读取数量失败：${pending.error}"
            else -> null
        }
        binding.pendingHint.isVisible = hint != null
        binding.pendingHint.text = hint
        val usable = connected && !running && !pending.clearing && !otherBusy && !liveActive
        binding.refreshCountButton.isEnabled = usable && !pending.loading
        binding.clearDeviceButton.isEnabled = usable

        // Start controls vs progress.
        binding.idleGroup.isVisible = !running
        binding.progressGroup.isVisible = running
        binding.collectButton.isEnabled = usable
        binding.advanceSwitch.isEnabled = usable

        when (state) {
            is FcbDumpManager.State.Collecting -> {
                val total = state.total
                if (total != null && total > 0) {
                    binding.collectProgress.isIndeterminate = false
                    binding.collectProgress.max = total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    binding.collectProgress.setProgressCompat(state.received, true)
                    binding.progressText.text = "已接收 ${state.received} / $total 条"
                } else {
                    binding.collectProgress.isIndeterminate = true
                    binding.progressText.text = "已接收 ${state.received} 条"
                }
                binding.cancelButton.isEnabled = true
            }
            is FcbDumpManager.State.Saving -> {
                binding.collectProgress.isIndeterminate = true
                binding.progressText.text = "校验通过，正在保存 ${state.count} 条…"
                binding.cancelButton.isEnabled = false
            }
            else -> Unit
        }

        // Outcome box.
        val result: Pair<String, Tone>? = when (state) {
            is FcbDumpManager.State.Done -> {
                val text = buildString {
                    append("获取完成：收到 ${state.received} 条，新增 ${state.inserted} 条")
                    val duplicates = state.received - state.inserted
                    if (duplicates > 0) append("（$duplicates 条已存在）")
                    append(if (state.advanced) "。已在眼镜上标记为已读。" else "。眼镜上的记录保持未读。")
                    state.warning?.let { append("\n$it") }
                }
                text to if (state.warning == null) Tone.OK else Tone.WARN
            }
            FcbDumpManager.State.NoData -> "眼镜上没有新的记录。" to Tone.OFF
            FcbDumpManager.State.Cancelled -> "已取消，眼镜上的记录未变动。" to Tone.OFF
            is FcbDumpManager.State.Failed -> "获取失败：${state.message}" to Tone.ERROR
            else -> null
        }
        binding.resultText.isVisible = result != null
        if (result != null) {
            binding.resultText.text = result.first
            binding.resultText.applyTone(result.second)
        }
    }
}
