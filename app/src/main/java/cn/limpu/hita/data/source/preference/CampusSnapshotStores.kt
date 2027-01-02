package cn.limpu.hita.data.source.preference

import android.content.Context
import cn.limpu.hita.data.model.campus.CampusLibrarySnapshot
import cn.limpu.hita.data.model.campus.CampusPortalCardSnapshot
import cn.limpu.hita.data.model.eas.EASToken
import com.google.gson.Gson
import java.security.MessageDigest

/** 图书馆公开信息快照缓存：按校区分键，互不覆盖，不含个人数据。 */
internal class CampusLibrarySnapshotStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    fun load(campus: EASToken.Campus): CampusLibrarySnapshot? {
        val raw = prefs.getString(key(campus), null) ?: return null
        return runCatching { gson.fromJson(raw, CampusLibrarySnapshot::class.java) }.getOrNull()
            ?.takeIf { it.campus == campus }
    }

    fun save(snapshot: CampusLibrarySnapshot) {
        prefs.edit().putString(key(snapshot.campus), gson.toJson(snapshot)).apply()
    }

    private fun key(campus: EASToken.Campus): String = "campus_library_snapshot_${campus.name}"

    companion object {
        private const val PREFS_NAME = "campus_library_snapshots_v1"
    }
}

/** 本部/威海校园卡非敏感快照缓存：按校区 + 学号作用域哈希分键，换账号绝不读到上一人的余额。 */
internal class CampusPortalCardSnapshotStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    fun load(campus: EASToken.Campus, ownerKey: String): CampusPortalCardSnapshot? {
        if (ownerKey.isBlank()) return null
        val raw = prefs.getString(key(campus, ownerKey), null) ?: return null
        return runCatching { gson.fromJson(raw, CampusPortalCardSnapshot::class.java) }.getOrNull()
            ?.takeIf { it.campus == campus && it.ownerKey == ownerKey }
    }

    fun save(snapshot: CampusPortalCardSnapshot) {
        if (snapshot.ownerKey.isBlank()) return
        prefs.edit().putString(key(snapshot.campus, snapshot.ownerKey), gson.toJson(snapshot)).apply()
    }

    private fun key(campus: EASToken.Campus, ownerKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(ownerKey.toByteArray(Charsets.UTF_8))
        val shortHash = digest.take(12).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "portal_card_${campus.name}_$shortHash"
    }

    private companion object {
        const val PREFS_NAME = "campus_portal_card_snapshots_v1"
    }
}
