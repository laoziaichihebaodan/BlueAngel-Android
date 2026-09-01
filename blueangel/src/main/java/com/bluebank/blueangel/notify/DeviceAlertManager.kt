package com.bluebank.blueangel.notify

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import com.bluebank.blueangel.BlueAngelApp
import com.bluebank.blueangel.R
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.SelCommands
import com.bluebank.blueangel.ble.sel.SelProtocol
import com.bluebank.blueangel.data.db.LogEntryDao
import com.bluebank.blueangel.data.db.LogEntryEntity
import com.bluebank.blueangel.data.preferences.AppPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

/** Bridges device-initiated SEL NOTIFY frames to Android notifications and log history. */
@Singleton
class DeviceAlertManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connectionManager: ConnectionManager,
    private val logDao: LogEntryDao,
    private val preferences: AppPreferences,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    private var collectJob: Job? = null

    fun start() {
        if (started) return
        started = true
        scope.launch {
            connectionManager.protocolFlow.collect { protocol ->
                collectJob?.cancel()
                if (protocol != null) collectJob = collectEvents(protocol)
            }
        }
    }

    private fun collectEvents(protocol: SelProtocol): Job = scope.launch {
        protocol.events.collect { event ->
            when (event) {
                is SelProtocol.SelEvent.Notify -> handleNotify(event)
                SelProtocol.SelEvent.Disconnected -> {
                    log(LogEntryEntity.Category.CONNECTION, LogEntryEntity.Level.WARNING, "设备连接断开")
                }
            }
        }
    }

    private suspend fun handleNotify(event: SelProtocol.SelEvent.Notify) {
        val (title, body) = describe(event)
        Timber.i("Device alert: %s - %s", title, body)
        log(LogEntryEntity.Category.DEVICE_ALERT, LogEntryEntity.Level.WARNING, "$title：$body")
        if (preferences.notificationsEnabled) postNotification(title, body)
    }

    private fun describe(event: SelProtocol.SelEvent.Notify): Pair<String, String> =
        when (event.group to event.command) {
            SelCommands.GROUP_NOTIFY_ALERTS to SelCommands.NOTIFY_UV_HIGH -> {
                val uvMilli = if (event.data.size >= 4) {
                    ByteBuffer.wrap(event.data).order(ByteOrder.LITTLE_ENDIAN).int
                } else -1
                val uvText = if (uvMilli >= 0) "UV指数 %.1f".format(uvMilli / 1000.0) else "当前紫外线"
                "紫外线暴露提醒" to "$uvText 已超过安全阈值，请减少暴晒"
            }
            SelCommands.GROUP_NOTIFY_ALERTS to SelCommands.NOTIFY_LOW_BATTERY -> {
                val percent = event.data.firstOrNull()?.toInt()?.and(0xFF) ?: -1
                "低电量提醒" to if (percent >= 0) "眼镜电量剩余 $percent%" else "眼镜电量不足，请及时充电"
            }
            SelCommands.GROUP_NOTIFY_ALERTS to SelCommands.NOTIFY_DEVICE_ERROR ->
                "设备错误" to "设备报告错误：${event.data.toHexString()}"
            else -> "设备通知" to "group=${event.group}, command=${event.command}, data=${event.data.toHexString()}"
        }

    private fun postNotification(title: String, body: String) {
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val pending = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(context, BlueAngelApp.ALERT_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            context.getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, notification)
        } catch (error: SecurityException) {
            Timber.w(error, "notification permission missing")
        }
    }

    private suspend fun log(
        category: LogEntryEntity.Category,
        level: LogEntryEntity.Level,
        message: String,
    ) {
        logDao.insert(
            LogEntryEntity(
                timestamp = System.currentTimeMillis(),
                category = category,
                level = level,
                message = message,
            )
        )
    }

    private fun ByteArray.toHexString(): String =
        if (isEmpty()) "<empty>" else joinToString(" ") { "%02X".format(it) }

    companion object {
        private const val NOTIFICATION_ID = 1001
    }
}
