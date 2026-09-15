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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Observes device-initiated SEL NOTIFY frames (firmware ble_sync pushes) and
 * surfaces the user-visible ones.
 *
 * The current firmware pushes aggregated FCB records (IMU/SLS/UV aggregates,
 * wear events, cycle counters) — there are no dedicated alert frames. Routine
 * sensor records are only logged; wear on/off events additionally raise a
 * system notification. Record persistence itself is handled by SyncManager.
 */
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
        Timber.i(
            "Device push: %s ts=%d (%d bytes)",
            SelCommands.recordName(event.recordId), event.timestamp, event.data.size,
        )
        when (event.recordId) {
            SelCommands.RECORD_WEAR_EVENT -> {
                val worn = event.data.firstOrNull()?.toInt() == 1
                val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                    .format(Date(event.timestamp * 1000))
                val title = if (worn) "已佩戴" else "已摘下"
                val body = "$time 检测到眼镜${if (worn) "佩戴" else "摘下"}"
                log(LogEntryEntity.Category.DEVICE_ALERT, LogEntryEntity.Level.INFO, "$title：$body")
                if (preferences.notificationsEnabled) postNotification(title, body)
            }
            else -> {
                // Routine sensor record — stored by SyncManager; log at INFO only.
                log(
                    LogEntryEntity.Category.SYNC,
                    LogEntryEntity.Level.INFO,
                    "收到设备推送：${SelCommands.recordName(event.recordId)}（${event.data.size} 字节）",
                )
            }
        }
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
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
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

    companion object {
        private const val NOTIFICATION_ID = 1001
    }
}
