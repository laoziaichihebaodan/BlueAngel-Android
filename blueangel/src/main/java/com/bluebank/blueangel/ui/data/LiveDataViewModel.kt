package com.bluebank.blueangel.ui.data

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.dump.FcbDumpManager
import com.bluebank.blueangel.live.LiveStreamKind
import com.bluebank.blueangel.live.LiveStreamManager
import com.bluebank.blueangel.operation.OperationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class LiveDataViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val liveStream: LiveStreamManager,
    private val dumpManager: FcbDumpManager,
    connectionManager: ConnectionManager,
    operationCoordinator: OperationCoordinator,
) : ViewModel() {

    val connectionState = connectionManager.state
    val activeOperation = operationCoordinator.activeOperation
    val state = liveStream.state
    val countQuerying = dumpManager.countQuerying

    private val _selectedKind = MutableStateFlow(LiveStreamKind.CAP)
    val selectedKind: StateFlow<LiveStreamKind> = _selectedKind

    private val _autoScroll = MutableStateFlow(true)
    val autoScroll: StateFlow<Boolean> = _autoScroll

    private val _exporting = MutableStateFlow(false)
    val exporting: StateFlow<Boolean> = _exporting

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        viewModelScope.launch {
            liveStream.messages.collect { _messages.send(it) }
        }
    }

    fun selectKind(kind: LiveStreamKind) {
        if (state.value.isActive) return
        if (_selectedKind.value == kind) return
        _selectedKind.value = kind
        // Rows belong to the previously selected sensor; start the new type clean.
        if (state.value.rows.isNotEmpty()) liveStream.clearBuffer()
    }

    fun setAutoScroll(enabled: Boolean) {
        _autoScroll.value = enabled
    }

    fun start() {
        val error = liveStream.start(_selectedKind.value)
        if (error != null) _messages.trySend(error)
    }

    fun stop() = liveStream.stop()

    fun clearBuffer() = liveStream.clearBuffer()

    fun dismissError() = liveStream.dismissError()

    /** Stop a running stream when the app is closed so the device is not left streaming. */
    override fun onCleared() {
        if (state.value.isActive) liveStream.stop()
        super.onCleared()
    }

    fun export(uri: Uri) {
        if (_exporting.value) return
        _exporting.value = true
        viewModelScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    liveStream.exportCsv(stream)
                }
                _messages.send("已导出 $rows 条实时数据")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.e(t, "live CSV export failed")
                _messages.send("导出失败：${t.message ?: "未知错误"}")
            } finally {
                _exporting.value = false
            }
        }
    }
}
