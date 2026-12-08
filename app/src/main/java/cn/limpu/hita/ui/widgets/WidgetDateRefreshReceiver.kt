package cn.limpu.hita.ui.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Keep the desktop date moving when the main app is closed. */
class WidgetDateRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WidgetRefreshScheduler.ACTION_DATE_REFRESH,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                if (!WidgetUtils.hasAnyWidget(context)) return
                WidgetUtils.sendRefreshToAll(context)
                WidgetRefreshScheduler.scheduleDateRefresh(context)
            }
        }
    }
}
