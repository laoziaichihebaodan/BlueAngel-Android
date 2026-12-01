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
    operationCoordinator: OperationCoordinator,
) : ViewModel() {

    val connectionState = connectionManager.state
    val target = connectionManager.target
    val lastError = connectionManager.lastError
    val info = repository.info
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

    fun factoryReset() = runAction("恢复出厂设置", "已恢复出厂设置，设备正在重启") {
        repository.reset(factory = true)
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
