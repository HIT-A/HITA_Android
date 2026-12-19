package cn.limpu.hita.data.repository

import android.app.Application
import android.content.Context
import javax.inject.Inject
import android.content.SharedPreferences
import com.limpu.component.data.SharedPreferenceBooleanLiveData
import com.limpu.component.data.booleanLiveData

private const val SP_NAME = "eas_settings"
private const val KEY_AUTO_REIMPORT = "auto_reimport"
private const val KEY_AUTO_REIMPORT_LAST_TS = "auto_reimport_last_ts"

class EasSettingsRepository @Inject constructor(application: Application) {
    private val preference: SharedPreferences =
        application.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)

    val autoReimportLiveData: SharedPreferenceBooleanLiveData =
        preference.booleanLiveData(KEY_AUTO_REIMPORT, true)

    init {
        // Default to enabled for existing users if the key was never set.
        if (!preference.contains(KEY_AUTO_REIMPORT)) {
            preference.edit().putBoolean(KEY_AUTO_REIMPORT, true).apply()
        }
    }

    fun setAutoReimport(enabled: Boolean) {
        preference.edit().putBoolean(KEY_AUTO_REIMPORT, enabled).apply()
    }

    fun isAutoReimportEnabled(): Boolean {
        return preference.getBoolean(KEY_AUTO_REIMPORT, true)
    }

    // 旧全局时间戳没有归属，不能让其他账号的成功记录压制第一次检查。
    private fun syncKey(account: String, undergraduate: Boolean): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(account.toByteArray())
        val id = digest.take(12).joinToString("") { "%02x".format(it) }
        return "$KEY_AUTO_REIMPORT_LAST_TS.$id.$undergraduate"
    }

    fun getLastAutoReimportTs(account: String, undergraduate: Boolean): Long =
        preference.getLong(syncKey(account, undergraduate), 0L)

    fun setLastAutoReimportTs(account: String, undergraduate: Boolean, ts: Long) {
        preference.edit().putLong(syncKey(account, undergraduate), ts).apply()
    }
}
