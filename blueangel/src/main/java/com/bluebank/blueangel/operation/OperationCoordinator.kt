package com.bluebank.blueangel.operation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** App-wide device operation lock: OTA, sync, calibration and writes are mutually exclusive. */
@Singleton
class OperationCoordinator @Inject constructor() {

    enum class Operation { NONE, SYNC, CALIBRATION, OTA, SETTINGS }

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
        if (_activeOperation.value == Operation.NONE && operation != Operation.NONE) return
        if (_activeOperation.value == operation) _activeOperation.value = Operation.NONE
    }

    fun isBusy(): Boolean = _activeOperation.value != Operation.NONE
}
