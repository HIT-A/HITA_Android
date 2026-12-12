package cn.limpu.hita.data.source.preference

import android.content.Context
import android.content.SharedPreferences
import cn.limpu.hita.data.model.eas.ExamItem
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.WeakHashMap

private const val SP_NAME = "exam_cache"
private const val KEY_ENTRIES = "entries_v1"
private const val MAX_ENTRIES = 8

/**
 * 考试列表的本地快照（只存远端拉到的考试，不含本地备忘录）。
 *
 * 进页面先用快照渲染、再后台刷新；刷新失败时快照继续可看，页面只加一条「数据是旧的」提示。
 * 按账号与学期隔离，同一台设备换账号或换学期都不会读到别人的、别的学期的考试。
 */
class ExamCacheStore(context: Context, private val gson: Gson = defaultGson) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
    private val cache = synchronized(caches) { caches.getOrPut(preferences) { DecodedEntries() } }

    data class Snapshot(val exams: List<ExamItem>, val cachedAtMillis: Long)

    fun read(ownerKey: String, termId: String?): Snapshot? = synchronized(cache) {
        val entry = entries()[entryKey(ownerKey, termId)] ?: return null
        Snapshot(entry.exams.map { it.detached() }, entry.cachedAtMillis)
    }

    fun save(ownerKey: String, termId: String?, exams: List<ExamItem>) = synchronized(cache) {
        val key = entryKey(ownerKey, termId)
        val remote = exams.mapNotNull { if (it.isMemo()) null else it.detached() }
        val previous = entries()
        if (remote.isEmpty() && key !in previous) return@synchronized

        // Read/modify/write is atomic across ViewModels. Evict an older key even if the clock
        // moves backwards or two refreshes finish within the same millisecond.
        val next = LinkedHashMap(previous)
        next.remove(key)
        if (remote.isNotEmpty()) {
            while (next.size >= MAX_ENTRIES) {
                next.remove(next.minBy { it.value.cachedAtMillis }.key)
            }
            next[key] = Entry(remote, System.currentTimeMillis())
        }
        val raw = next.takeIf { it.isNotEmpty() }?.let { gson.toJson(it) }
        preferences.edit().putString(KEY_ENTRIES, raw).apply()
        cache.replace(raw, next)
    }

    fun clear() = synchronized(cache) {
        preferences.edit().clear().apply()
        cache.replace(null, emptyMap())
    }

    private fun entryKey(ownerKey: String, termId: String?): String =
        "$ownerKey|${termId?.trim().orEmpty().ifEmpty { "current" }}"

    private fun entries(): Map<String, Entry> {
        val raw = preferences.getString(KEY_ENTRIES, null)
        if (raw == cache.raw) return cache.entries
        // Keep the original disk format. An external clear, old build or malformed payload
        // must invalidate the decoded snapshot before returning anything from it.
        val parsed = if (raw == null) emptyMap() else runCatching {
            gson.fromJson<Map<String, Entry>>(raw, entriesType).orEmpty()
                .mapValues { (_, entry) -> entry.copy(exams = entry.exams.filterNot(ExamItem::isMemo)) }
        }.getOrDefault(emptyMap())
        cache.replace(raw, parsed)
        return parsed
    }

    // ExamItem is mutable. The private cache must never share its elements with a caller.
    private fun ExamItem.detached() = ExamItem().also { copy ->
        copy.memoId = memoId
        copy.courseName = courseName
        copy.examDate = examDate
        copy.examTime = examTime
        copy.examType = examType
        copy.examLocation = examLocation
        copy.termName = termName
        copy.termId = termId
        copy.campusName = campusName
    }

    data class Entry(val exams: List<ExamItem>, val cachedAtMillis: Long)

    private class DecodedEntries {
        var raw: String? = null
        var entries: Map<String, Entry> = emptyMap()
        fun replace(source: String?, decoded: Map<String, Entry>) {
            raw = source
            entries = decoded
        }
    }

    private companion object {
        val defaultGson = Gson()
        val caches = WeakHashMap<SharedPreferences, DecodedEntries>()
        val entriesType = object : TypeToken<Map<String, Entry>>() {}.type
    }
}
