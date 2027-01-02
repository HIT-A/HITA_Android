package cn.limpu.hita.ui.campus

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import cn.limpu.hita.R
import cn.limpu.hita.utils.ActivityUtils
import java.util.Locale

/** 校园服务网页链接打开器：HTTPS 走应用内 InternalWebActivity，HTTP 按网络安全约定交系统浏览器。 */
internal object CampusLinkOpener {
    fun open(activity: Activity, title: String, url: String) {
        val scheme = runCatching { Uri.parse(url).scheme?.lowercase(Locale.ROOT) }.getOrNull()
        if (scheme == "https") {
            ActivityUtils.startInternalWebActivity(activity, title, url)
            return
        }
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(activity, R.string.campus_open_browser_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
