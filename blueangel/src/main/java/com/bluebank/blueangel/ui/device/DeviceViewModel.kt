package com.bluebank.blueangel.ui.device

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.device.DeviceInfoRepository
import com.bluebank.blueangel.operation.OperationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class DeviceViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val repository: DeviceInfoRepository,
    private val operationCoordinator: OperationCoordinator,
) : ViewModel() {

    val connectionState = connectionManager.state
    val target = connectionManager.target
    val lastError = connectionManager.lastError
    val info = repository.info
    val sysStatus = repository.sysStatus
    val activeOperation = operationCoordinator.activeOperation

    private val _syncingTime = MutableStateFlow(false)
    val syncingTime: StateFlow<Boolean> = _syncingTime

    private val _actionRunning = MutableStateFlow(false)
    val actionRunning: StateFlow<Boolean> = _actionRunning

    /** One-shot messages for a Snackbar. */
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    fun refresh() {
        if (activeOperation.value != OperationCoordinator.Operation.NONE) return
        viewModelScope.launch { repository.refresh() }
    }

    /** Refresh only the SYS_STATUS_GET section. */
    fun refreshStatus() {
        if (activeOperation.value != OperationCoordinator.Operation.NONE) return
        viewModelScope.launch { repository.readStatus() }
    }

    /** Read SYS_LASTERR_GET (the device clears the stored error on read). */
    fun readLastError() {
        if (activeOperation.value != OperationCoordinator.Operation.NONE) return
        viewModelScope.launch { repository.readLastError() }
    }

    fun syncTime() {
        if (_syncingTime.value || activeOperation.value != OperationCoordinator.Operation.NONE) return
        _syncingTime.value = true
        viewModelScope.launch {
            try {
                repository.syncTime()
                _messages.send("时间已同步")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.w(t, "time sync failed")
                _messages.send("时间同步失败：${t.message ?: "未知错误"}")
            } finally {
                _syncingTime.value = false
            }
        }
    }

    fun reboot() = runAction("重启", "设备正在重启，稍后会自动重连") {
        repository.reset(factory = false)
    }

    /**
     * Factory reset now also erases the device FCB log and rejects every
     * command with BUSY until the erase finishes and the device reboots, so
     * the whole app is locked until the link drops.
     */
    fun factoryReset() {
        if (_actionRunning.value || activeOperation.value != OperationCoordinator.Operation.NONE) return
        if (!operationCoordinator.tryStart(OperationCoordinator.Operation.FACTORY)) return
        _actionRunning.value = true
        viewModelScope.launch {
            try {
                repository.reset(factory = true)
                _messages.send("已接受恢复出厂设置，正在擦除数据，完成后设备将重启")
            } catch (e: CancellationException) {
                operationCoordinator.finish(OperationCoordinator.Operation.FACTORY)
                throw e
            } catch (t: Throwable) {
                operationCoordinator.finish(OperationCoordinator.Operation.FACTORY)
                Timber.w(t, "恢复出厂设置 failed")
                _messages.send("恢复出厂设置失败：${t.message ?: "未知错误"}")
            } finally {
                _actionRunning.value = false
            }
        }
    }

    fun writeSerialNumber(serial: String) = runAction("写入序列号", "序列号已写入") {
        repository.writeSerialNumber(serial)
    }

    fun setMode(mode: Int) = runAction(
        "切换模式",
        if (mode == BleProtoDefs.MODE_SHIPPING) "已进入运输模式，设备即将关机" else "工作模式已切换",
    ) {
        repository.setMode(mode)
    }

    /** Run one device command and report its outcome as a message. */
    private fun runAction(name: String, success: String, block: suspend () -> Unit) {
        if (_actionRunning.value || activeOperation.value != OperationCoordinator.Operation.NONE) return
        _actionRunning.value = true
        viewModelScope.launch {
            try {
                block()
                _messages.send(success)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.w(t, "%s failed", name)
                _messages.send("${name}失败：${t.message ?: "未知错误"}")
            } finally {
                _actionRunning.value = false
            }
        }
    }

    fun reconnect() {
        if (!connectionManager.reconnect()) _messages.trySend("没有可重连的设备")
    }

    fun disconnect() = connectionManager.disconnect()
}
