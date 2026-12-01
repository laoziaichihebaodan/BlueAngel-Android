package com.bluebank.blueangel.ui.data

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.data.db.FcbRecordEntity
import com.bluebank.blueangel.dump.FcbDumpManager
import com.bluebank.blueangel.operation.OperationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class DataViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dumpManager: FcbDumpManager,
    connectionManager: ConnectionManager,
    operationCoordinator: OperationCoordinator,
) : ViewModel() {

    val connectionState = connectionManager.state
    val activeOperation = operationCoordinator.activeOperation
    val dumpState = dumpManager.state
    val pending = dumpManager.pending

    val advanceCursor = MutableStateFlow(true)

    private val _exporting = MutableStateFlow(false)
    val exporting: StateFlow<Boolean> = _exporting

    val localCount: StateFlow<Int> =
        dumpManager.localCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val records: StateFlow<List<FcbRecordEntity>> =
        dumpManager.latestRecords.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    fun refreshPending() = dumpManager.refreshPendingCount()

    fun setAdvanceCursor(advance: Boolean) {
        advanceCursor.value = advance
    }

    fun collect(advanceCursor: Boolean) = dumpManager.start(advanceCursor)

    fun cancel() = dumpManager.cancel()

    fun dismissResult() = dumpManager.dismissResult()

    fun clearDevice() {
        viewModelScope.launch {
            try {
                dumpManager.clearDevice()
                _messages.send("眼镜已开始清空存储，可能需要几分钟")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.w(t, "LOG_CLEAR failed")
                _messages.send("清空失败：${t.message ?: "未知错误"}")
            }
        }
    }

    fun clearLocal() {
        viewModelScope.launch {
            dumpManager.clearLocal()
            _messages.send("本地记录已清空")
        }
    }

    fun export(uri: Uri) {
        if (_exporting.value) return
        _exporting.value = true
        viewModelScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    dumpManager.exportCsv(stream)
                }
                _messages.send("已导出 $rows 条记录")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.e(t, "CSV export failed")
                _messages.send("导出失败：${t.message ?: "未知错误"}")
            } finally {
                _exporting.value = false
            }
        }
    }
}
