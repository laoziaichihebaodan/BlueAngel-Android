package com.bluebank.blueangel.ui.device

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.proto.BleProtoClient
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.databinding.DialogSerialBinding
import com.bluebank.blueangel.databinding.FragmentDeviceBinding
import com.bluebank.blueangel.databinding.ViewInfoRowBinding
import com.bluebank.blueangel.device.DeviceInfoRepository.Clock
import com.bluebank.blueangel.device.DeviceInfoRepository.DeviceInfo
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import com.bluebank.blueangel.ui.Formats
import com.bluebank.blueangel.ui.Tone
import com.bluebank.blueangel.ui.applyTone
import com.bluebank.blueangel.ui.scanner.ScannerActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 设备 tab: who is connected, its clock, and the SYS_* information. */
@AndroidEntryPoint
class DeviceFragment : Fragment(R.layout.fragment_device) {

    private val viewModel: DeviceViewModel by viewModels()

    private var binding: FragmentDeviceBinding? = null
    private var clock: Clock? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentDeviceBinding.bind(view).also { this.binding = it }

        binding.rowFirmware.label.text = "固件版本"
        binding.rowHardware.label.text = "硬件版本"
        binding.rowSerial.label.text = "序列号"
        binding.rowProtocol.label.text = "协议版本"
        binding.rowMode.label.text = "工作模式"
        binding.rowMtu.label.text = "MTU"

        binding.swipeRefresh.setOnRefreshListener { viewModel.refresh() }
        binding.syncTimeButton.setOnClickListener { viewModel.syncTime() }
        binding.reconnectButton.setOnClickListener {
            if (viewModel.connectionState.value == ConnectionManager.State.CONNECTING) {
                viewModel.disconnect()
            } else {
                viewModel.reconnect()
            }
        }
        binding.changeDeviceButton.setOnClickListener { changeDevice() }
        binding.disconnectButton.setOnClickListener { viewModel.disconnect() }

        binding.actionSerial.title.text = "写入序列号"
        binding.actionSerial.subtitle.text = "设置眼镜的客户序列号"
        binding.actionSerial.root.setOnClickListener { showSerialDialog() }
        binding.actionMode.title.text = "切换工作模式"
        binding.actionMode.subtitle.text = "正常 / 开发者 / 运输（关机）"
        binding.actionMode.root.setOnClickListener { showModeDialog() }
        binding.actionReboot.title.text = "重启设备"
        binding.actionReboot.subtitle.text = "连接会短暂断开后自动恢复"
        binding.actionReboot.root.setOnClickListener {
            confirm("重启设备？", "眼镜会立即重启，连接将短暂断开后自动恢复。", "重启") {
                viewModel.reboot()
            }
        }
        binding.actionFactoryReset.title.text = "恢复出厂设置"
        binding.actionFactoryReset.title.setTextColor(
            ContextCompat.getColor(requireContext(), R.color.ba_error)
        )
        binding.actionFactoryReset.subtitle.text = "清除眼镜上的设置和计数数据并重启"
        binding.actionFactoryReset.root.setOnClickListener {
            confirm(
                "恢复出厂设置？",
                "眼镜上的用户设置、开发者设置和计数数据会被清除，然后设备重启。此操作无法撤销。" +
                    "存储的记录不受影响，如需清除请在“数据”页清空眼镜存储。",
                "恢复出厂",
            ) { viewModel.factoryReset() }
        }

        val owner = viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        viewModel.connectionState,
                        viewModel.target,
                        viewModel.lastError,
                        viewModel.activeOperation,
                        viewModel.actionRunning,
                    ) { state, target, error, operation, actionRunning ->
                        renderConnection(binding, state, target, error, operation, actionRunning)
                    }.collect {}
                }
                launch { viewModel.info.collect { renderInfo(binding, it) } }
                launch {
                    combine(viewModel.syncingTime, viewModel.activeOperation) { syncing, op ->
                        syncing to op
                    }.collect { (syncing, op) ->
                        binding.syncTimeButton.isEnabled = !syncing && op == Operation.NONE
                        binding.syncTimeButton.text = if (syncing) "正在同步…" else "同步为手机时间"
                    }
                }
                launch {
                    viewModel.messages.collect {
                        Snackbar.make(binding.root, it, Snackbar.LENGTH_SHORT).show()
                    }
                }
                // The device clock keeps running between reads: tick it locally.
                launch {
                    while (isActive) {
                        renderClock(binding)
                        delay(1000)
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    private fun renderConnection(
        binding: FragmentDeviceBinding,
        state: ConnectionManager.State,
        target: ConnectionManager.Target?,
        error: String?,
        operation: Operation,
        actionRunning: Boolean,
    ) {
        binding.deviceName.text = target?.name ?: "BlueAngel 眼镜"
        binding.deviceAddress.text = target?.address ?: "尚未选择设备"

        val upgrading = operation == Operation.OTA
        val ready = state == ConnectionManager.State.READY
        val connecting = state == ConnectionManager.State.CONNECTING
        binding.heroStatus.text = when {
            upgrading -> "正在升级固件，数据通道已暂停"
            ready -> "已连接，可以读取信息、获取数据和升级固件"
            connecting -> "正在连接…"
            error != null -> "未连接 · $error"
            else -> "未连接"
        }
        binding.disconnectedActions.isVisible = !ready && !upgrading
        binding.reconnectButton.text = if (connecting) "取消连接" else "重新连接"
        binding.reconnectButton.isEnabled = connecting || target != null
        binding.connectedContent.isVisible = ready
        // Management commands, refresh and disconnect would break a running transfer.
        val idle = operation == Operation.NONE
        binding.swipeRefresh.isEnabled = ready && idle
        binding.disconnectButton.isEnabled = idle
        val actionsEnabled = idle && !actionRunning
        listOf(
            binding.actionSerial, binding.actionMode, binding.actionReboot, binding.actionFactoryReset,
        ).forEach { row ->
            row.root.isEnabled = actionsEnabled
            row.root.alpha = if (actionsEnabled) 1f else 0.4f
        }
    }

    private fun renderInfo(binding: FragmentDeviceBinding, info: DeviceInfo) {
        binding.swipeRefresh.isRefreshing = info.loading && info.loaded
        val placeholder = if (info.loading) "读取中…" else "—"

        binding.rowFirmware.value.text = info.firmwareVersion ?: placeholder
        binding.rowHardware.value.text = info.hardwareStage?.let(::hardwareStageName) ?: placeholder
        binding.rowSerial.value.text = when {
            info.serialNumber == null -> placeholder
            info.serialNumber.isEmpty() -> "未写入"
            else -> info.serialNumber
        }
        binding.rowProtocol.value.text = info.protocolVersion ?: placeholder
        binding.rowMtu.value.text = info.mtu?.toString() ?: placeholder
        setOptionalRow(binding.rowMode, info.mode?.let(::modeName))

        binding.infoError.isVisible = info.error != null
        binding.infoError.text = info.error

        clock = info.clock
        renderClock(binding)
    }

    private fun renderClock(binding: FragmentDeviceBinding) {
        val clock = clock
        if (clock == null) {
            binding.deviceTime.text = "—"
            binding.timeStatus.isVisible = false
            return
        }
        binding.timeStatus.isVisible = true
        if (!clock.isSynced) {
            binding.deviceTime.text = "开机 ${Formats.duration(clock.nowUnixSeconds())}"
            binding.timeStatus.text = "时钟未设置，记录时间戳不可用"
            binding.timeStatus.applyTone(Tone.ERROR)
            return
        }
        binding.deviceTime.text = Formats.dateTime(clock.nowUnixSeconds())
        val drift = clock.driftSeconds()
        if (abs(drift) <= DRIFT_TOLERANCE_SECONDS) {
            binding.timeStatus.text = "与手机时间一致"
            binding.timeStatus.applyTone(Tone.OK)
        } else {
            val direction = if (drift > 0) "快" else "慢"
            binding.timeStatus.text = "比手机$direction ${Formats.duration(drift)}"
            binding.timeStatus.applyTone(Tone.WARN)
        }
    }

    private fun setOptionalRow(row: ViewInfoRowBinding, value: String?) {
        row.root.isVisible = value != null
        row.value.text = value
    }

    private fun hardwareStageName(stage: Int): String = when (stage) {
        0 -> "POC"
        1 -> "P1"
        2 -> "EVT1"
        3 -> "EVT2"
        4 -> "DVT"
        5 -> "PVT"
        else -> "Stage $stage"
    }

    private fun modeName(mode: Int): String = when (mode) {
        BleProtoDefs.MODE_NORMAL -> "正常"
        BleProtoDefs.MODE_SHIPPING -> "运输"
        BleProtoDefs.MODE_DEVELOPER -> "开发者"
        else -> "未知 (0x%02X)".format(mode)
    }

    private fun confirm(title: String, message: String, action: String, onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("取消", null)
            .setPositiveButton(action) { _, _ -> onConfirm() }
            .show()
    }

    private fun showSerialDialog() {
        val dialogBinding = DialogSerialBinding.inflate(layoutInflater)
        dialogBinding.serialInput.setText(viewModel.info.value.serialNumber.orEmpty())
        dialogBinding.serialInput.doAfterTextChanged { dialogBinding.serialLayout.error = null }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("写入序列号")
            .setView(dialogBinding.root)
            .setNegativeButton("取消", null)
            .setPositiveButton("写入", null)
            .show()
        // Validate before closing, so a bad value keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val serial = dialogBinding.serialInput.text?.toString().orEmpty().trim()
            if (BleProtoClient.isValidSerial(serial)) {
                viewModel.writeSerialNumber(serial)
                dialog.dismiss()
            } else {
                dialogBinding.serialLayout.error = "请输入 1–16 位字母、数字或符号，不含空格和中文"
            }
        }
    }

    private fun showModeDialog() {
        val modes = intArrayOf(
            BleProtoDefs.MODE_NORMAL, BleProtoDefs.MODE_DEVELOPER, BleProtoDefs.MODE_SHIPPING,
        )
        val labels = arrayOf("正常模式", "开发者模式", "运输模式（关机）")
        var selected = modes.indexOf(viewModel.info.value.mode ?: BleProtoDefs.MODE_NORMAL)
            .coerceAtLeast(0)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("切换工作模式")
            .setSingleChoiceItems(labels, selected) { _, which -> selected = which }
            .setNegativeButton("取消", null)
            .setPositiveButton("应用") { _, _ ->
                val mode = modes[selected]
                if (mode == BleProtoDefs.MODE_SHIPPING) {
                    confirm(
                        "进入运输模式？",
                        "眼镜会立即关机并断开连接，之后需要重新开机才能再次连接。",
                        "关机",
                    ) { viewModel.setMode(mode) }
                } else {
                    viewModel.setMode(mode)
                }
            }
            .show()
    }

    private fun changeDevice() {
        viewModel.disconnect()
        startActivity(Intent(requireContext(), ScannerActivity::class.java))
        requireActivity().finish()
    }

    private companion object {
        const val DRIFT_TOLERANCE_SECONDS = 3L
    }
}
