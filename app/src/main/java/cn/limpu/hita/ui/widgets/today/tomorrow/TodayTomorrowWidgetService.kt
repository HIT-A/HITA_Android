package cn.limpu.hita.ui.widgets.today.tomorrow

import android.content.Intent
import android.widget.RemoteViewsService

class TodayTomorrowWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        TodayTomorrowRemoteViewsFactory(this, intent)
}
