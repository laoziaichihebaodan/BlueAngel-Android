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
import com.bluebank.blueangel.device.DeviceInfoRepository.SystemStatus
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

        binding.sysRtcLabel.text = "设备时间"
        binding.sysWatchdogLabel.text = "看门狗"
        binding.sysStorageLabel.text = "外部存储"
        binding.sysStreamLabel.text = "传输状态"
        binding.sysI2cLabel.text = "I2C 设备"
        binding.sysSpiLabel.text = "SPI 设备"
        binding.sysLastErrorLabel.text = "最近错误"
        binding.sysStatusRefreshButton.setOnClickListener { viewModel.refreshStatus() }
        binding.sysLastErrorButton.setOnClickListener {
            confirm(
                "读取最近错误？",
                "读取后设备端会清除该错误记录，清除后无法再次查询。",
                "读取",
            ) { viewModel.readLastError() }
        }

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
        binding.actionSerial.subtitle.text = "设置眼镜的客户序列号（需开发者模式）"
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
        binding.actionFactoryReset.subtitle.text = "清除设置、计数数据和 FCB 记录并重启"
        binding.actionFactoryReset.root.setOnClickListener {
            confirm(
                "恢复出厂设置？",
                "眼镜上的用户设置、开发者设置、计数数据以及 FCB 记录都会被清除，然后设备重启。" +
                    "擦除 FCB 记录可能需要几分钟，期间设备会拒绝其他命令。序列号不受影响，此操作无法撤销。",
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
                launch { viewModel.sysStatus.collect { renderSystemStatus(binding, it) } }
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
        val factoryResetting = operation == Operation.FACTORY
        val ready = state == ConnectionManager.State.READY
        val connecting = state == ConnectionManager.State.CONNECTING
        binding.heroStatus.text = when {
            upgrading -> "正在升级固件，数据通道已暂停"
            factoryResetting -> "正在恢复出厂设置：设备正在擦除 FCB 数据，可能需要几分钟，完成后会自动重启"
            operation == Operation.LIVE -> "实时数据流正在运行，设备操作暂不可用；请先在「数据 · 实时数据」停止"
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
        val statusEnabled = ready && idle && !actionRunning
        binding.sysStatusRefreshButton.isEnabled = statusEnabled
        binding.sysLastErrorButton.isEnabled = statusEnabled
        binding.sysStatusRefreshButton.alpha = if (statusEnabled) 1f else 0.4f
        binding.sysLastErrorButton.alpha = if (statusEnabled) 1f else 0.4f
    }

    private fun renderSystemStatus(binding: FragmentDeviceBinding, status: SystemStatus) {
        val bits = status.status
        val placeholder = if (status.statusLoading) "读取中…" else "—"
        if (bits == null) {
            listOf(
                binding.sysRtcValue, binding.sysWatchdogValue, binding.sysStorageValue,
                binding.sysStreamValue, binding.sysI2cValue, binding.sysSpiValue,
            ).forEach { view ->
                view.text = placeholder
                view.applyTone(Tone.OFF)
            }
        } else {
            setStatusValue(
                binding.sysRtcValue,
                if (bits and BleProtoDefs.SysStatus.RTC != 0L) "已同步" else "未同步",
                if (bits and BleProtoDefs.SysStatus.RTC != 0L) Tone.OK else Tone.WARN,
            )
            setStatusValue(
                binding.sysWatchdogValue,
                if (bits and BleProtoDefs.SysStatus.WDR_EN != 0L) "运行中" else "未启用",
                if (bits and BleProtoDefs.SysStatus.WDR_EN != 0L) Tone.OK else Tone.OFF,
            )
            setStatusValue(
                binding.sysStorageValue,
                if (bits and BleProtoDefs.SysStatus.MEMFULL != 0L) "已满/不可用" else "正常",
                if (bits and BleProtoDefs.SysStatus.MEMFULL != 0L) Tone.ERROR else Tone.OK,
            )
            setStatusValue(
                binding.sysStreamValue,
                if (bits and BleProtoDefs.SysStatus.STREAM_EN != 0L) "采集/传输中" else "空闲",
                if (bits and BleProtoDefs.SysStatus.STREAM_EN != 0L) Tone.WARN else Tone.OFF,
            )
            setStatusValue(
                binding.sysI2cValue,
                if (bits and BleProtoDefs.SysStatus.I2C_DEV != 0L) "正常" else "异常",
                if (bits and BleProtoDefs.SysStatus.I2C_DEV != 0L) Tone.OK else Tone.ERROR,
            )
            setStatusValue(
                binding.sysSpiValue,
                if (bits and BleProtoDefs.SysStatus.SPI_DEV != 0L) "正常" else "异常",
                if (bits and BleProtoDefs.SysStatus.SPI_DEV != 0L) Tone.OK else Tone.ERROR,
            )
        }
        binding.sysStatusHint.isVisible = status.statusError != null
        binding.sysStatusHint.text = status.statusError?.let { "读取系统状态失败：$it" }

        val lastErrorText: String
        val lastErrorTone: Tone
        when {
            status.lastErrorLoading -> {
                lastErrorText = "读取中…"
                lastErrorTone = Tone.OFF
            }
            status.lastErrorError != null -> {
                lastErrorText = "读取失败：${status.lastErrorError}"
                lastErrorTone = Tone.WARN
            }
            status.lastError == null -> {
                lastErrorText = "—"
                lastErrorTone = Tone.OFF
            }
            status.lastError == 0 -> {
                lastErrorText = "无"
                lastErrorTone = Tone.OFF
            }
            else -> {
                lastErrorText = "${alarmName(status.lastError)}（ID ${status.lastError}）"
                lastErrorTone = Tone.WARN
            }
        }
        setStatusValue(binding.sysLastErrorValue, lastErrorText, lastErrorTone)
    }

    private fun setStatusValue(view: android.widget.TextView, text: String, tone: Tone) {
        view.text = text
        view.applyTone(tone)
    }

    private fun alarmName(id: Int): String = when (id) {
        0 -> "低电量"
        1 -> "电量严重不足"
        2 -> "充电故障"
        3 -> "CAP 传感器故障"
        4 -> "SLS 传感器故障"
        5 -> "UV 传感器故障"
        6 -> "IMU 传感器故障"
        7 -> "存储已满"
        8 -> "OTA 升级失败"
        9 -> "BLE 同步超时"
        10 -> "FCB 初始化故障"
        11 -> "看门狗复位"
        12 -> "系统异常复位"
        13 -> "电池欠压"
        14 -> "电池放电过流"
        15 -> "电池充电过流"
        16 -> "电池温度过低"
        17 -> "电池温度过高"
        18 -> "CAP 传感器校准故障"
        19 -> "CAP 传感器运行故障"
        else -> "未知错误"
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
        val mode = viewModel.info.value.mode
        if (mode != null && mode != BleProtoDefs.MODE_DEVELOPER) {
            Snackbar.make(
                requireView(),
                "写入序列号需要先切换到开发者模式",
                Snackbar.LENGTH_SHORT,
            ).show()
            return
        }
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
                dialogBinding.serialLayout.error = "请输入 1–14 位字母、数字或符号，不含空格和中文"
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
