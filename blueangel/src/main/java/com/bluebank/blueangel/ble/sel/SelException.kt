package com.bluebank.blueangel.ble.sel

/** Base class for all SEL protocol errors. */
sealed class SelException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Device answered with a NACK frame. [reason] is the LUX NACK reason code. */
class SelNackException(val reason: Int) : SelException(
    when (reason) {
        LuxFrame.NACK_INVALID_DATA_LEN -> "设备拒绝命令：数据长度无效"
        LuxFrame.NACK_INVALID_COMMAND -> "设备拒绝命令：命令不存在或暂不支持"
        LuxFrame.NACK_INVALID_MODE -> "设备拒绝命令：当前模式不允许执行"
        else -> "设备拒绝命令：未知原因 0x%02X".format(reason)
    }
)

/** No ACK/NACK received within the command timeout. */
class SelTimeoutException(message: String = "设备响应超时") : SelException(message)

/** Connection dropped while commands were in flight or queued. */
class SelDisconnectedException(
    message: String = "BLE 连接已断开",
    cause: Throwable? = null,
) : SelException(message, cause)

/** Protocol-level failure (malformed frame, channel error). */
class SelProtocolException(message: String, cause: Throwable? = null) : SelException(message, cause)
