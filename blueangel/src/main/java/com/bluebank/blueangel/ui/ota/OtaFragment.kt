package com.bluebank.blueangel.ui.ota

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.databinding.FragmentOtaBinding
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import com.bluebank.blueangel.ui.Formats
import com.bluebank.blueangel.ui.Tone
import com.bluebank.blueangel.ui.applyTone
import com.bluebank.blueangel.ui.ota.OtaViewModel.OtaState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** 升级 tab: pick a package, then watch upload → test → reset → confirm. */
@AndroidEntryPoint
class OtaFragment : Fragment(R.layout.fragment_ota) {

    // Activity scope: switching tabs must not cancel a running upgrade.
    private val viewModel: OtaViewModel by activityViewModels()

    private val filePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(viewModel::selectFirmware) }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentOtaBinding.bind(view)
        binding.rowCurrent.label.text = "当前固件版本"

        binding.selectFile.setOnClickListener { filePicker.launch(arrayOf("*/*")) }
        binding.pauseResume.setOnClickListener { viewModel.pauseResume() }
        binding.cancelOta.setOnClickListener { viewModel.cancel() }
        binding.startOta.setOnClickListener {
            val file = viewModel.selectedFile.value ?: return@setOnClickListener
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("开始升级？")
                .setMessage("将把 ${file.name} 写入眼镜并重启。升级过程约需数分钟，期间请勿关闭应用或让眼镜远离手机。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始") { _, _ -> viewModel.startOta() }
                .show()
        }

        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        viewModel.state,
                        viewModel.selectedFile,
                        viewModel.connectionState,
                        viewModel.activeOperation,
                    ) { state, file, connection, operation ->
                        render(binding, state, file, connection, operation)
                    }.collect {}
                }
                launch {
                    viewModel.deviceInfo.collect { info ->
                        binding.rowCurrent.value.text = info.firmwareVersion ?: "—"
                    }
                }
            }
        }
    }

    private fun render(
        binding: FragmentOtaBinding,
        state: OtaState,
        file: OtaViewModel.SelectedFile?,
        connection: ConnectionManager.State,
        operation: Operation,
    ) {
        val running = state.isRunning
        val otherBusy = operation != Operation.NONE && operation != Operation.OTA

        binding.fileName.text = file?.name ?: "未选择固件包"
        binding.fileDetail.text = when {
            file == null -> "支持 .bin 或 MCUboot .zip"
            file.size != null -> Formats.fileSize(file.size)
            else -> "已选择"
        }
        binding.selectFile.isEnabled = !running
        binding.selectFile.text = if (file == null) "选择" else "更换"

        binding.startOta.isVisible = !running
        binding.startOta.isEnabled = file != null && connection == ConnectionManager.State.READY && !otherBusy
        binding.startOta.text = when {
            connection != ConnectionManager.State.READY -> "设备未连接"
            otherBusy -> "设备正忙（${operation.label}）"
            file == null -> "请先选择固件包"
            state is OtaState.Failed || state is OtaState.Cancelled -> "重新升级"
            else -> "开始升级"
        }
        binding.runningActions.isVisible = running
        val uploading = state is OtaState.Uploading || state is OtaState.Paused
        binding.pauseResume.isEnabled = uploading
        binding.cancelOta.isEnabled = uploading
        binding.pauseResume.text = if (state is OtaState.Paused) "继续" else "暂停"

        // Status line, percent and bar.
        val progress = when (state) {
            is OtaState.Uploading -> state.progress
            is OtaState.Paused -> state.progress
            OtaState.Testing, OtaState.Resetting, OtaState.Confirming, OtaState.Success -> 100
            else -> 0
        }
        binding.status.text = when (state) {
            OtaState.Idle -> "等待开始"
            OtaState.Preparing -> "正在准备…"
            is OtaState.Uploading ->
                if (state.bytesPerSecond > 0) "正在上传 · ${Formats.fileSize(state.bytesPerSecond)}/s"
                else "正在上传"
            is OtaState.Paused -> "已暂停"
            OtaState.Testing -> "正在校验固件…"
            OtaState.Resetting -> "设备正在重启并切换固件…"
            OtaState.Confirming -> "正在确认新固件…"
            OtaState.Success -> "升级完成"
            OtaState.Cancelled -> "已取消"
            is OtaState.Failed -> "升级失败"
        }
        binding.percent.text = if (running || state == OtaState.Success) "$progress%" else ""
        binding.progressBar.isIndeterminate =
            state == OtaState.Preparing || state == OtaState.Resetting
        if (!binding.progressBar.isIndeterminate) binding.progressBar.setProgressCompat(progress, true)

        // Phase strip: 0 upload, 1 test, 2 reset, 3 confirm, 4 all done.
        val phase = when (state) {
            OtaState.Preparing, is OtaState.Uploading, is OtaState.Paused -> 0
            OtaState.Testing -> 1
            OtaState.Resetting -> 2
            OtaState.Confirming -> 3
            OtaState.Success -> 4
            else -> -1
        }
        listOf(binding.stepUpload, binding.stepTest, binding.stepReset, binding.stepConfirm)
            .forEachIndexed { index, step -> styleStep(step, index, phase) }

        val message: Pair<String, Tone>? = when (state) {
            OtaState.Success -> (
                if (connection == ConnectionManager.State.READY) "新固件已生效，已重新连接眼镜。"
                else "新固件已生效，正在重新连接眼镜。"
            ) to Tone.OK
            OtaState.Cancelled -> "升级已取消，眼镜仍在运行原固件。" to Tone.OFF
            is OtaState.Failed -> state.error to Tone.ERROR
            else -> null
        }
        binding.message.isVisible = message != null
        if (message != null) {
            binding.message.text = message.first
            binding.message.applyTone(message.second)
        }
    }

    private fun styleStep(step: TextView, index: Int, phase: Int) {
        val color = when {
            phase < 0 -> com.google.android.material.R.attr.colorOutline
            index < phase -> com.google.android.material.R.attr.colorOnSurfaceVariant
            index == phase -> androidx.appcompat.R.attr.colorPrimary
            else -> com.google.android.material.R.attr.colorOutline
        }
        val typed = android.util.TypedValue()
        step.context.theme.resolveAttribute(color, typed, true)
        step.setTextColor(
            if (typed.resourceId != 0) ContextCompat.getColor(step.context, typed.resourceId)
            else typed.data
        )
        step.alpha = if (phase in 0..3 && index > phase) 0.6f else 1f
    }
}
