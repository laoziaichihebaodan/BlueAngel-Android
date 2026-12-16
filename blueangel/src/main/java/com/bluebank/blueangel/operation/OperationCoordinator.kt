package com.bluebank.blueangel.operation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** App-wide lock for long device operations: FCB dump, storage erase, live stream and OTA are mutually exclusive. */
@Singleton
class OperationCoordinator @Inject constructor() {

    enum class Operation(val label: String) {
        NONE(""),
        DUMP("正在获取数据"),
        CLEAR("正在清空眼镜存储"),
        LIVE("实时数据流运行中"),
        FACTORY("正在恢复出厂设置"),
        OTA("正在升级固件"),
    }

    private val _activeOperation = MutableStateFlow(Operation.NONE)
    val activeOperation: StateFlow<Operation> = _activeOperation

    @Synchronized
    fun tryStart(operation: Operation): Boolean {
        if (operation == Operation.NONE || _activeOperation.value != Operation.NONE) return false
        _activeOperation.value = operation
        return true
    }

    @Synchronized
    fun finish(operation: Operation) {
        if (_activeOperation.value == operation) _activeOperation.value = Operation.NONE
    }

    fun isBusy(): Boolean = _activeOperation.value != Operation.NONE
}
