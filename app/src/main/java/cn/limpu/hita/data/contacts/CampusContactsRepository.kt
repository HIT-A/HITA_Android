package cn.limpu.hita.data.contacts

import android.content.Context
import cn.limpu.hita.data.model.eas.EASToken
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.EnumMap
import javax.inject.Inject
import javax.inject.Singleton

/** 随 App 发布的一校三区离线通讯录仓库；每个校区在进程内只解码与建索引一次，按需读取指定校区。 */
@Singleton
class CampusContactsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private class CachedEntry(
        val directory: CampusContactsDirectory,
        val index: ContactsSearchIndex,
    )

    private val lock = Any()
    private val cache = EnumMap<ContactsCampus, CachedEntry>(ContactsCampus::class.java)

    fun directory(campus: ContactsCampus): CampusContactsDirectory = cached(campus).directory

    fun directoryForEastCampus(campus: EASToken.Campus): CampusContactsDirectory =
        directory(ContactsCampus.fromEastCampus(campus))

    fun search(
        campus: ContactsCampus,
        query: String? = null,
        category: ContactCategory? = null,
        limit: Int? = null,
    ): ContactsSearchResult {
        val entry = cached(campus)
        return CampusContactsSearch.search(
            directory = entry.directory,
            index = entry.index,
            query = query,
            category = category,
            limit = limit,
        )
    }

    private fun cached(campus: ContactsCampus): CachedEntry {
        synchronized(lock) {
            cache[campus]?.let { return it }
            val text = context.assets.open(campus.assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val directory = CampusContactsParser.parse(text, campus)
            val entry = CachedEntry(directory, ContactsSearchIndex.build(directory))
            cache[campus] = entry
            return entry
        }
    }
}
