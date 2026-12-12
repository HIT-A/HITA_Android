package cn.limpu.hita.ui.widgets

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import cn.limpu.hita.data.work.WidgetRefreshWorker
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

object WidgetRefreshScheduler {
    private const val UNIQUE_WORK_NAME = "today_widget_refresh"
    internal const val ACTION_DATE_REFRESH = "cn.limpu.hita.action.WIDGET_DATE_REFRESH"

    // Serialize the startup check with widget removal, so a stale check can't re-enqueue work.
    @Synchronized
    internal fun scheduleIfInstalled(context: Context) {
        if (WidgetUtils.hasAnyWidget(context)) schedule(context)
    }

    @Synchronized
    fun schedule(context: Context) {
        scheduleDateRefresh(context)
        val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(15, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiresBatteryNotLow(false)
                    .build()
            )
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    internal fun scheduleDateRefresh(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val refresh = dateRefreshIntent(context, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        // The desktop date only needs refreshing when the device can show it.
        alarms.setAndAllowWhileIdle(
            AlarmManager.RTC, nextRefreshAt(Instant.now(), ZoneId.systemDefault()), refresh,
        )
    }

    internal fun nextRefreshAt(now: Instant, zone: ZoneId): Long =
        now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    @Synchronized
    fun cancel(context: Context) {
        dateRefreshIntent(context, PendingIntent.FLAG_NO_CREATE)?.let { refresh ->
            context.getSystemService(AlarmManager::class.java)?.cancel(refresh)
            refresh.cancel()
        }
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    private fun dateRefreshIntent(context: Context, flag: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, 0, Intent(context, WidgetDateRefreshReceiver::class.java).setAction(ACTION_DATE_REFRESH),
            flag or PendingIntent.FLAG_IMMUTABLE,
        )
}
