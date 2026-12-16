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
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.databinding.FragmentLiveDataBinding
import com.bluebank.blueangel.live.LiveFormats
import com.bluebank.blueangel.live.LiveStreamKind
import com.bluebank.blueangel.live.LiveStreamManager
import com.bluebank.blueangel.live.LiveStreamManager.State
import com.bluebank.blueangel.live.LiveStreamManager.UiState
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import com.bluebank.blueangel.ui.Tone
import com.bluebank.blueangel.ui.applyTone
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 数据 tab · 实时数据: start/stop a sensor stream (CAP / ACC / GYR / SLS1 /
 * SLS2 / UV) and watch rows arrive in a horizontally scrollable table.
 */
@AndroidEntryPoint
class LiveDataFragment : Fragment(R.layout.fragment_live_data) {

    private val viewModel: LiveDataViewModel by activityViewModels()

    private val createCsv = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> uri?.let(viewModel::export) }

    private var lastBoundKind: LiveStreamKind? = null
    private var lastRowsVersion = -1L

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentLiveDataBinding.bind(view)
        val density = resources.displayMetrics.density
        lastBoundKind = null
        lastRowsVersion = -1L

        val adapter = LiveRowAdapter()
        binding.liveRowList.layoutManager = LinearLayoutManager(requireContext())
        binding.liveRowList.adapter = adapter
        binding.liveRowList.itemAnimator = null

        binding.liveKindValue.text = viewModel.selectedKind.value.label
        binding.liveKindSelector.setOnClickListener {
            if (viewModel.state.value.isActive) return@setOnClickListener
            LiveKindPopup(
                anchor = binding.liveKindSelector,
                selected = viewModel.selectedKind.value,
                onDismissed = {
                    binding.liveKindArrow.animate().rotation(0f).setDuration(150).start()
                },
                onSelected = { viewModel.selectKind(it) },
            ).also {
                binding.liveKindArrow.animate().rotation(180f).setDuration(150).start()
                it.show()
            }
        }

        binding.liveStartButton.setOnClickListener { viewModel.start() }
        binding.liveStopButton.setOnClickListener { viewModel.stop() }
        binding.liveClearButton.setOnClickListener { viewModel.clearBuffer() }
        binding.liveAutoScrollSwitch.isChecked = viewModel.autoScroll.value
        binding.liveAutoScrollSwitch.setOnCheckedChangeListener { _, checked ->
            viewModel.setAutoScroll(checked)
        }
        binding.liveExportButton.setOnClickListener {
            val kind = viewModel.state.value.kind ?: viewModel.selectedKind.value
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            createCsv.launch("blueangel_live_${kind.tag}_$stamp.csv")
        }
        binding.liveStatePill.setOnClickListener { viewModel.dismissError() }

        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        viewModel.state,
                        viewModel.connectionState,
                        viewModel.activeOperation,
                        viewModel.selectedKind,
                        viewModel.countQuerying,
                    ) { state, connection, operation, kind, querying ->
                        Render(state, connection, operation, kind, querying)
                    }.collect { render(binding, adapter, it, density) }
                }
                launch {
                    combine(viewModel.exporting, viewModel.state) { exporting, state ->
                        exporting to state.rows.size
                    }.collect { (exporting, rows) ->
                        binding.liveExportButton.isEnabled = rows > 0 && !exporting
                        binding.liveExportButton.text = if (exporting) "导出中…" else "导出 CSV"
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

    private data class Render(
        val state: UiState,
        val connection: ConnectionManager.State,
        val operation: Operation,
        val kind: LiveStreamKind,
        val queryingCount: Boolean,
    )

    private fun render(
        binding: FragmentLiveDataBinding,
        adapter: LiveRowAdapter,
        r: Render,
        density: Float,
    ) {
        val state = r.state
        val active = state.isActive
        val ready = r.connection == ConnectionManager.State.READY
        val displayKind = if (active) state.kind ?: r.kind else r.kind

        // Rebuild the table header when the shown data type changes.
        if (lastBoundKind != displayKind) {
            lastBoundKind = displayKind
            adapter.setKind(displayKind)
            adapter.buildHeader(binding.liveHeaderRow, density)
            // RecyclerView cannot measure wrap_content width reliably inside a
            // HorizontalScrollView; give the header and the list an explicit
            // width equal to the sum of the column widths.
            val tableWidth = displayKind.columns.sumOf { (it.widthDp * density).toInt() } +
                (2 * TABLE_PADDING_DP * density).toInt()
            binding.liveHeaderRow.layoutParams = binding.liveHeaderRow.layoutParams.apply {
                width = tableWidth
            }
            binding.liveRowList.layoutParams = binding.liveRowList.layoutParams.apply {
                width = tableWidth
            }
            binding.liveTableTitle.text = "实时数据 · ${displayKind.label}"
        }

        // Selector + start/stop state.
        val selectingEnabled = !active
        binding.liveKindSelector.isEnabled = selectingEnabled
        binding.liveKindSelector.alpha = if (selectingEnabled) 1f else 0.6f
        if (!active && binding.liveKindValue.text.toString() != r.kind.label) {
            binding.liveKindValue.text = r.kind.label
        }

        val blockHint = when {
            !ready -> "请先连接设备"
            r.operation == Operation.LIVE && active -> null
            r.operation == Operation.DUMP -> "正在获取 FCB 数据，完成后再开启实时流"
            r.operation != Operation.NONE -> "设备正忙：${r.operation.label}，请稍候"
            r.queryingCount -> "正在统计 FCB 数量，请稍候"
            else -> null
        }
        binding.liveStartButton.isEnabled = active.not() && blockHint == null
        binding.liveStopButton.isEnabled = active
        binding.liveBlockHint.isVisible = blockHint != null
        binding.liveBlockHint.text = blockHint

        binding.liveKindHint.text = when (r.kind) {
            LiveStreamKind.SLS1, LiveStreamKind.SLS2 ->
                "SLS 由设备按采样周期推送（默认约 60 秒/条），开启后请等待下一次采样。"
            LiveStreamKind.UV ->
                "UV 由设备按采样周期推送（默认约 60 秒/条），开启后请等待下一次采样。"
            LiveStreamKind.ACC, LiveStreamKind.GYR ->
                "IMU 需先在设备上开启对应传感器（ODR 非关闭），否则设备会拒绝开启。"
            LiveStreamKind.CAP -> "按设备扫描周期推送接近感应（CAP）原始数据。"
        }

        // State pill.
        val (pillText, pillTone) = when (state.state) {
            State.ENABLING -> "正在开启…" to Tone.WARN
            State.STREAMING -> "推流中 · ${displayKind.label}" to Tone.OK
            State.STOPPING -> "正在停止…" to Tone.WARN
            State.ERROR -> (state.error ?: "开启失败") to Tone.ERROR
            State.IDLE -> when {
                state.error != null -> state.error to Tone.WARN
                !ready -> "未连接" to Tone.OFF
                else -> "未开启" to Tone.OFF
            }
        }
        binding.liveStatePill.text = pillText
        binding.liveStatePill.applyTone(pillTone)

        // Statistics.
        binding.liveCountValue.text = state.receivedCount.toString()
        binding.liveRateValue.text = "${state.ratePerSecond} /s"
        binding.liveTsValue.text = when {
            state.lastDeviceTs <= 0L -> "--"
            BleProtoDefs.isTimeSynced(state.lastDeviceTs) ->
                LiveFormats.deviceTime(state.lastDeviceTs)
            else -> "未校时"
        }
        binding.liveErrorValue.text = state.parseErrors.toString()

        // Table rows. Rows is a snapshot of the last MAX_ROWS samples; new
        // samples append and, once full, drop from the front, so a plain
        // replace is both simple and correct for the 2000-row cap.
        val rows = state.rows
        if (state.rowsVersion != lastRowsVersion) {
            lastRowsVersion = state.rowsVersion
            adapter.submitList(rows) {
                if (viewModel.autoScroll.value && rows.isNotEmpty()) {
                    binding.liveRowList.scrollToPosition(rows.size - 1)
                }
            }
        }
        binding.liveEmptyText.isVisible = rows.isEmpty()
        binding.liveTableScroll.isVisible = rows.isNotEmpty()
        binding.liveEmptyText.text = when {
            active && r.kind.isSlow ->
                "实时流已开启，等待设备下一次 ${r.kind.label} 采样（默认约 60 秒一条）…"
            active -> "实时流已开启，等待设备数据…"
            state.state == State.ERROR -> "开启失败：${state.error ?: "未知错误"}"
            r.kind.isSlow ->
                "选择数据类型后点击“开始”。${r.kind.label} 由设备按采样周期推送（默认约 60 秒/条），" +
                    "若长时间无数据，请确认设备传感器采样已启动。"
            else -> "选择数据类型后点击“开始”，设备就会持续推送实时数据。"
        }
        binding.liveClearButton.isEnabled = rows.isNotEmpty()

        // Footer hint.
        binding.liveRowHint.text = when {
            rows.isEmpty() -> "最多保留 ${LiveStreamManager.MAX_ROWS} 条"
            rows.size >= LiveStreamManager.MAX_ROWS ->
                "显示最近 ${rows.size} 条（已满，旧数据自动丢弃）"
            else -> "显示 ${rows.size} 条 · 共接收 ${state.receivedCount} 条"
        }
    }

    private companion object {
        const val TABLE_PADDING_DP = 8f
    }
}
