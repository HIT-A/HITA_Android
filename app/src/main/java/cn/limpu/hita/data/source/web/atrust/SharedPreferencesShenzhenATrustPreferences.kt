package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import android.content.SharedPreferences

internal class SharedPreferencesShenzhenATrustPreferences(context: Context) :
    ShenzhenATrustPreferences {

    private val storage: SharedPreferences =
        context.applicationContext.getSharedPreferences(STORAGE_NAME, Context.MODE_PRIVATE)

    override var enabled: Boolean
        get() = storage.getBoolean(KEY_ENABLED, false)
        set(value) {
            storage.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    override var lastConnectedAt: Long
        get() = storage.getLong(KEY_LAST_CONNECTED_AT, 0L)
        set(value) {
            storage.edit().putLong(KEY_LAST_CONNECTED_AT, value).apply()
        }

    private companion object {
        const val STORAGE_NAME = "shenzhen_atrust_tunnel"
        const val KEY_ENABLED = "enabled"
        const val KEY_LAST_CONNECTED_AT = "last_connected_at"
    }
}
