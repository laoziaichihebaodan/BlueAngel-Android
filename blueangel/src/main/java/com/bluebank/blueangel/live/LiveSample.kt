package com.bluebank.blueangel.live

import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.ble.proto.s16
import com.bluebank.blueangel.ble.proto.s32
import com.bluebank.blueangel.ble.proto.toHex
import com.bluebank.blueangel.ble.proto.u16
import com.bluebank.blueangel.ble.proto.u32
import com.bluebank.blueangel.ble.proto.u8
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One decoded real-time sensor record (STREAM_ENABLE data stream). */
data class LiveSample(
    /** Monotonic sample sequence within one stream session (UI diffing only). */
    val seq: Long = 0,
    val hostMs: Long,
    /** Device timestamp converted to Unix seconds (uptime when uncalibrated). */
    val deviceTs: Long,
    val objectId: Int,
    val attrId: Int,
    /** Value bytes exactly as sent on the wire (for the raw hex column / CSV). */
    val raw: ByteArray,
    // CAP / ACC / GYR
    val v0: Long = 0,
    val v1: Long = 0,
    val v2: Long = 0,
    val v3: Long = 0,
    val range: Int = 0,
    // SLS
    val fdState: Int = 0,
    val tintMs: Long = 0,
    val gain: Int = 0,
    val channels: IntArray = IntArray(0),
    val channelMask: Int = 0,
    // UV
    val uva: Int = 0,
    val uvb: Int = 0,
    val tempX2: Int = 0,
) {
    /** Cell texts in the same order as [LiveStreamKind.columns]. */
    fun cells(kind: LiveStreamKind): List<String> {
        val host = LiveFormats.hostTime(hostMs)
        val device = deviceTimeText()
        return when (kind) {
            LiveStreamKind.CAP -> listOf(
                host, device, v0.toString(), v1.toString(), v2.toString(),
                v3.toString(), range.toString(), raw.toHex(" "),
            )
            LiveStreamKind.ACC, LiveStreamKind.GYR -> listOf(
                host, device, v0.toString(), v1.toString(), v2.toString(),
                range.toString(), raw.toHex(" "),
            )
            LiveStreamKind.SLS1, LiveStreamKind.SLS2 -> buildList {
                add(host)
                add(device)
                add(fdState.toString())
                add(tintMs.toString())
                add(gain.toString())
                for (i in channels.indices) {
                    add(if (channelMask and (1 shl i) != 0) channels[i].toString() else "--")
                }
                add(raw.toHex(" "))
            }
            LiveStreamKind.UV -> listOf(
                host, device, uva.toString(), uvb.toString(),
                "%.1f".format(Locale.US, tempX2 / 2.0),
                tintMs.toString(), gain.toString(), raw.toHex(" "),
            )
        }
    }

    /** CSV fields in the same order as [LiveStreamKind.csvHeader]. */
    fun csvFields(kind: LiveStreamKind): List<String> {
        val head = listOf(
            LiveFormats.isoWithMs(hostMs),
            LiveFormats.isoSeconds(deviceTs),
            objectId.toString(),
            attrId.toString(),
        )
        val body = when (kind) {
            LiveStreamKind.CAP -> listOf(
                v0.toString(), v1.toString(), v2.toString(), v3.toString(),
                range.toString(),
            )
            LiveStreamKind.ACC, LiveStreamKind.GYR -> listOf(
                v0.toString(), v1.toString(), v2.toString(), range.toString(),
            )
            LiveStreamKind.SLS1, LiveStreamKind.SLS2 -> buildList {
                add(fdState.toString())
                add(tintMs.toString())
                add(gain.toString())
                for (i in channels.indices) {
                    add(if (channelMask and (1 shl i) != 0) channels[i].toString() else "")
                }
            }
            LiveStreamKind.UV -> listOf(
                uva.toString(), uvb.toString(),
                "%.1f".format(Locale.US, tempX2 / 2.0),
                tintMs.toString(), gain.toString(),
            )
        }
        return head + body + raw.toHex(" ")
    }

    private fun deviceTimeText(): String =
        if (BleProtoDefs.isTimeSynced(deviceTs)) LiveFormats.deviceTime(deviceTs) else "--"

    companion object {
        /** SLS channel ids reported by the firmware stream (ble_proto_stream.c). */
        val SLS_CHANNEL_IDS = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 16)
    }
}

/** Decodes STREAM_ENABLE value bytes; mirrors PC tool `LiveStreamController::onStreamRecord`. */
object LiveSampleParser {

    class ParseException(message: String) : Exception(message)

    fun parse(
        kind: LiveStreamKind,
        value: ByteArray,
        raw: ByteArray,
        hostMs: Long,
        objectId: Int,
        attrId: Int,
        seq: Long = 0,
    ): LiveSample {
        val size = value.size
        when (kind) {
            LiveStreamKind.CAP -> {
                if (size != 13) throw ParseException("实时流 CAP 长度错误: $size")
                return LiveSample(
                    seq = seq,
                    hostMs = hostMs,
                    deviceTs = BleProtoDefs.wireToUnix(value.u32(0)),
                    objectId = objectId,
                    attrId = attrId,
                    raw = raw,
                    v0 = value.u16(4).toLong(),
                    v1 = value.s16(6).toLong(),
                    v2 = value.u16(8).toLong(),
                    v3 = value.u16(10).toLong(),
                    range = value.u8(12),
                )
            }
            LiveStreamKind.ACC -> {
                if (size != 11) throw ParseException("实时流 ACC 长度错误: $size")
                return LiveSample(
                    seq = seq,
                    hostMs = hostMs,
                    deviceTs = BleProtoDefs.wireToUnix(value.u32(0)),
                    objectId = objectId,
                    attrId = attrId,
                    raw = raw,
                    v0 = value.s16(4).toLong(),
                    v1 = value.s16(6).toLong(),
                    v2 = value.s16(8).toLong(),
                    range = value.u8(10),
                )
            }
            LiveStreamKind.GYR -> {
                val ts = BleProtoDefs.wireToUnix(value.u32(0))
                return when (size) {
                    17 -> LiveSample(
                        seq = seq,
                        hostMs = hostMs,
                        deviceTs = ts,
                        objectId = objectId,
                        attrId = attrId,
                        raw = raw,
                        v0 = value.s32(4),
                        v1 = value.s32(8),
                        v2 = value.s32(12),
                        range = value.u8(16),
                    )
                    // Legacy object table format (s16 counts).
                    11 -> LiveSample(
                        seq = seq,
                        hostMs = hostMs,
                        deviceTs = ts,
                        objectId = objectId,
                        attrId = attrId,
                        raw = raw,
                        v0 = value.s16(4).toLong(),
                        v1 = value.s16(6).toLong(),
                        v2 = value.s16(8).toLong(),
                        range = value.u8(10),
                    )
                    else -> throw ParseException("实时流 GYR 长度错误: $size")
                }
            }
            LiveStreamKind.SLS1, LiveStreamKind.SLS2 -> {
                // 52 = TS4 + FD1 + TINT4 + GAIN1 + 14*(ID1+RAW2).
                // 46 is the legacy 12-channel length (missing CH14/CH16).
                if (size != 52 && size != 46) {
                    throw ParseException("实时流 SLS 长度错误: $size（应为 52）")
                }
                val channels = IntArray(LiveSample.SLS_CHANNEL_IDS.size)
                var mask = 0
                val records = minOf(14, (size - 10) / 3)
                for (i in 0 until records) {
                    val offset = 10 + i * 3
                    val id = value.u8(offset)
                    val index = LiveSample.SLS_CHANNEL_IDS.indexOf(id)
                    if (index >= 0) {
                        channels[index] = value.u16(offset + 1)
                        mask = mask or (1 shl index)
                    }
                }
                return LiveSample(
                    seq = seq,
                    hostMs = hostMs,
                    deviceTs = BleProtoDefs.wireToUnix(value.u32(0)),
                    objectId = objectId,
                    attrId = attrId,
                    raw = raw,
                    fdState = value.u8(4),
                    tintMs = value.u32(5),
                    gain = value.u8(9),
                    channels = channels,
                    channelMask = mask,
                )
            }
            LiveStreamKind.UV -> {
                if (size != 14) throw ParseException("实时流 UV 长度错误: $size")
                return LiveSample(
                    seq = seq,
                    hostMs = hostMs,
                    deviceTs = BleProtoDefs.wireToUnix(value.u32(0)),
                    objectId = objectId,
                    attrId = attrId,
                    raw = raw,
                    uva = value.u16(4),
                    uvb = value.u16(6),
                    tempX2 = value[8].toInt(),
                    tintMs = value.u32(9),
                    gain = value.u8(13),
                )
            }
        }
    }
}

/** Thread-safe time formats for live rows and CSV export. */
object LiveFormats {
    private val hostFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private val deviceFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss", Locale.US)
    }
    private val isoMsFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US)
    }
    private val isoSecondsFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    }

    fun hostTime(hostMs: Long): String = hostFormat.get()!!.format(Date(hostMs))

    fun deviceTime(unixSeconds: Long): String =
        deviceFormat.get()!!.format(Date(unixSeconds * 1000L))

    fun isoWithMs(hostMs: Long): String = isoMsFormat.get()!!.format(Date(hostMs))

    fun isoSeconds(unixSeconds: Long): String =
        isoSecondsFormat.get()!!.format(Date(unixSeconds * 1000L))
}
