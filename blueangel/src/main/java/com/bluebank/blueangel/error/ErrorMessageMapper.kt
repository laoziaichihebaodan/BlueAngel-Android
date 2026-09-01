package com.bluebank.blueangel.error

import com.bluebank.blueangel.ble.sel.SelDisconnectedException
import com.bluebank.blueangel.ble.sel.SelNackException
import com.bluebank.blueangel.ble.sel.SelProtocolException
import com.bluebank.blueangel.ble.sel.SelTimeoutException
import no.nordicsemi.android.mcumgr.exception.McuMgrException

/** Maps protocol/BLE/OTA exceptions to short user-facing Chinese messages. */
object ErrorMessageMapper {

    fun from(error: Throwable): String = when (error) {
        is SelNackException -> error.message ?: "设备拒绝了当前命令"
        is SelTimeoutException -> "设备响应超时，请确认眼镜仍在附近"
        is SelDisconnectedException -> error.message ?: "蓝牙连接已断开"
        is SelProtocolException -> "通信协议错误：${error.message ?: "未知错误"}"
        is McuMgrException -> "OTA 失败：${error.message ?: "设备管理协议错误"}"
        is SecurityException -> "缺少蓝牙或通知权限"
        else -> error.message ?: error.javaClass.simpleName
    }
}
