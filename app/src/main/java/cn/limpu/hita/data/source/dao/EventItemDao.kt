package cn.limpu.hita.data.source.dao

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TeacherInfo

data class TimetableEventRow(
    @Embedded val event: EventItem,
    val subjectColor: Int?,
    val subjectCode: String?,
)

// Use the same projection for Today, timetable and widget queries. Other campuses
// and non-academic data keep their existing code-independent display identity.
private const val DISPLAY_EVENTS = """
    SELECT events.*, subject.color AS subjectColor,
        CASE WHEN events.source = 'EAS_IMPORT' AND events.timetableId IN
            (SELECT id FROM timetable WHERE code LIKE 'SHENZHEN:%')
        THEN subject.code END AS subjectCode
    FROM events LEFT JOIN subject ON subject.id = events.subjectId
    WHERE events.hidden = 0 AND """

@Dao
interface EventItemDao {
    @Query("SELECT * FROM events WHERE timetableId=:id")
    fun allEventsIncludingHidden(id: String): List<EventItem>

    @Query("SELECT * FROM events WHERE timetableId=:id AND type='CLASS'")
    fun versionClasses(id: String): List<EventItem>
    @Query("DELETE FROM events WHERE timetableId=:id AND type='CLASS'")
    fun deleteVersionClasses(id: String)

    @Query("SELECT * FROM events WHERE timetableId = :id AND type = 'CLASS' AND hidden = 0")
    fun observeClassesFlow(id: String): kotlinx.coroutines.flow.Flow<List<EventItem>>

    /**
     * 批量保存事件。
     *
     * EventItem.id 是主键；导入链路会先生成稳定事件集合，再用 REPLACE 写入。
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun saveEvents(data: List<EventItem>)


    /**
     * 重新导入某个 EAS 学期课表时，只替换课程事件。
     *
     * 不删除考试：考试导入可能来自独立入口，且考试不一定随课程重新导入。
     * 不删除手动事件：用户自行添加的活动必须保留。
     */
    @Query("DELETE FROM events WHERE timetableId is :timetableId AND source is 'EAS_IMPORT' AND type is 'CLASS'")
    fun deleteCourseFromTimetable(timetableId: String)

    /** Source adoption must preserve manually added sessions and other event types. */
    @Query("DELETE FROM events WHERE timetableId = :timetableId AND subjectId IN (:subjectIds) AND source = 'EAS_IMPORT' AND type = 'CLASS'")
    fun deleteImportedClassesFromSubjectsSync(timetableId: String, subjectIds: List<String>)

    /**
     * 主课表 / 时间线使用的跨课表时间范围查询。
     *
     * 注意：这里故意不限制 timetableId；显示层或 Repository 需要根据当前场景做去重/过滤。
     */
    @Query(DISPLAY_EVENTS + "`from` < :toT AND `to` > :fromT")
    fun getEventsDuring(fromT: Long, toT: Long): LiveData<List<TimetableEventRow>>

    /** 按显示目标过滤的周窗口查询：只取给定课表集合内与窗口相交的事件。 */
    @Query(DISPLAY_EVENTS + "`from` < :toT AND `to` > :fromT AND events.timetableId IN (:timetableIds)")
    fun getEventsDuringForTimetables(fromT: Long, toT: Long, timetableIds: List<String>): LiveData<List<TimetableEventRow>>

    /** One local snapshot for the active timetable selection; changes to either table refresh it. */
    @Query(DISPLAY_EVENTS + "events.timetableId IN (:timetableIds)")
    fun observeTimetableEventRows(timetableIds: List<String>): kotlinx.coroutines.flow.Flow<List<TimetableEventRow>>

    /** One snapshot for today's and tomorrow's half-open windows. */
    @Query(DISPLAY_EVENTS + "`from` < :toT AND `to` > :fromT AND events.timetableId IN (:timetableIds)")
    fun observeEventsOverlappingForTimetables(fromT: Long, toT: Long, timetableIds: List<String>): kotlinx.coroutines.flow.Flow<List<TimetableEventRow>>

    /** Agenda window plus every exam in the same display scope, in one consistent snapshot. */
    @Query(DISPLAY_EVENTS + "events.timetableId IN (:timetableIds) AND (events.type = 'EXAM' OR (`from` < :toT AND `to` > :fromT))")
    fun observeAgendaAndExamsForTimetables(fromT: Long, toT: Long, timetableIds: List<String>): kotlinx.coroutines.flow.Flow<List<TimetableEventRow>>

    @Query(DISPLAY_EVENTS + "`from` < :toT AND `to` > :fromT AND events.timetableId IN (:timetableIds)")
    fun getEventsDuringForTimetablesSync(fromT: Long, toT: Long, timetableIds: List<String>): List<TimetableEventRow>

    @Query(DISPLAY_EVENTS + "`from` >= :fromT order by `from` asc LIMIT :limit")
    fun getEventsAfter(fromT: Long, limit: Int): LiveData<List<TimetableEventRow>>

    @Query("SELECT * FROM events WHERE `from` >= :fromT AND `from` < :toT AND type is 'EXAM' AND hidden = 0 order by `from` asc")
    fun getExamsDuring(fromT: Long, toT: Long): LiveData<List<EventItem>>

    @Query("SELECT * FROM events WHERE `from` >= :fromT AND `from` < :toT AND type is 'EXAM' AND timetableId IN (:timetableIds) AND hidden = 0 order by `from` asc")
    fun getExamsDuringForTimetables(fromT: Long, toT: Long, timetableIds: List<String>): LiveData<List<EventItem>>

    @Query("SELECT * FROM events WHERE `from` >= :fromT AND `from` < :toT AND type is 'EXAM' AND timetableId IN (:timetableIds) AND hidden = 0 order by `from` asc")
    fun getExamsDuringForTimetablesSync(fromT: Long, toT: Long, timetableIds: List<String>): List<EventItem>

    @Query(DISPLAY_EVENTS + "`from` >= :fromT AND events.timetableId IN (:timetableIds) order by `from` asc LIMIT :limit")
    fun getEventsAfterForTimetables(fromT: Long, limit: Int, timetableIds: List<String>): LiveData<List<TimetableEventRow>>

    @Query(DISPLAY_EVENTS + "`from` < :toT AND `to` > :fromT")
    fun getEventsDuringSync(fromT: Long, toT: Long): List<TimetableEventRow>

    @Query("SELECT * FROM events WHERE `from` >= :fromT AND `from` < :toT AND type is 'EXAM' AND hidden = 0 order by `from` asc")
    fun getExamsDuringSync(fromT: Long, toT: Long): List<EventItem>


    @Query("SELECT * FROM events WHERE subjectId is :subjectId AND hidden = 0")
    fun getClassesOfSubjectSync(subjectId: String): List<EventItem>

    @Query("SELECT * FROM events WHERE subjectId = :subjectId")
    fun getAllEventsOfSubjectSync(subjectId: String): List<EventItem>


    @Query("SELECT * FROM events WHERE subjectId is :subjectId AND hidden = 0 ORDER BY `from`")
    fun getClassesOfSubject(subjectId: String): LiveData<List<EventItem>>


    @Query("SELECT DISTINCT teacher,subject.name FROM events,subject WHERE events.timetableId is:timetableId  AND subject.timetableId is:timetableId  AND events.subjectId is subject.id AND events.teacher is NOT NULL AND events.hidden = 0")
    fun getTeachersOfTimetable(timetableId: String): LiveData<MutableList<TeacherInfo>>

    @Query("SELECT DISTINCT teacher FROM events WHERE subjectId is :subjectId AND timetableId is :timetableId AND teacher is NOT NULL AND hidden = 0")
    fun getTeachersOfSubject(timetableId: String, subjectId: String): LiveData<List<String>>


    @Query("SELECT count(*) from events where subjectId is :subjectId AND hidden = 0")
    fun countClassesOfSubject(subjectId: String): LiveData<Int>

    @Query("SELECT count(*) from events where subjectId is :subjectId and `to` < :ts AND hidden = 0")
    fun countClassesBeforeTimeOfSubject(subjectId: String, ts: Long): LiveData<Int>


    @Query("DELETE from events where timetableId in (:ids)")
    fun deleteEventsFromTimetablesSync(ids: List<String>)

    @Query("select id from events where timetableId in (:ids) AND hidden = 0")
    fun getEventIdsFromTimetablesSync(ids: List<String>):List<String>

    @Query("select id from events where timetableId is :timetableId AND hidden = 0")
    fun getEventIdsOfTimetableSync(timetableId: String):List<String>

    @Query("select * from events where id in (:ids) AND hidden = 0")
    fun getEventInIdsSync(ids: List<String>):List<EventItem>

    @Query("select * from events where timetableId is :timetableId AND hidden = 0")
    fun getEventsOfTimetableSync(timetableId: String):List<EventItem>

    /** 历史默认课表清理使用：判断一个课表是否为空。 */
    @Query("select count(*) from events where timetableId is :timetableId AND hidden = 0")
    fun countEventsOfTimetableSync(timetableId: String): Int

    /**
     * 历史默认课表清理使用。
     *
     * 如果一个默认课表里存在手动事件、考试或非 EAS 课程，就不能自动删除；
     * 只有纯 EAS 课程重复表才允许被清理。
     */
    @Query("select count(*) from events where timetableId is :timetableId and not (source is 'EAS_IMPORT' and type is 'CLASS') AND hidden = 0")
    fun countNonImportedClassEventsOfTimetableSync(timetableId: String): Int

    /** 历史默认课表清理和显示去重使用：只取 EAS 导入课程。 */
    @Query("select * from events where timetableId is :timetableId and source is 'EAS_IMPORT' and type is 'CLASS' AND hidden = 0")
    fun getImportedClassEventsOfTimetableSync(timetableId: String): List<EventItem>

    @Query("""
        SELECT events.*, subject.color AS subjectColor, subject.code AS subjectCode
        FROM events LEFT JOIN subject ON subject.id = events.subjectId
        WHERE events.timetableId = :timetableId AND events.source = 'EAS_IMPORT'
            AND events.type = 'CLASS' AND events.hidden = 0
    """)
    fun importedClassRows(timetableId: String): List<TimetableEventRow>

    /** 考试去重跨课表判断，避免同一场考试被导入到多张课表后重复提醒。 */
    @Query("SELECT * FROM events WHERE type is 'EXAM' AND hidden = 0")
    fun getExamEventsSync(): List<EventItem>

    @Query("select * from events where timetableId is :timetableId AND hidden = 0 order by name asc, `from` asc")
    fun getEventsOfTimetable(timetableId: String): LiveData<List<EventItem>>

    @Query("select * from events where timetableId is :timetableId and `from` < :toMs and `to` > :fromMs AND hidden = 0 order by `from` asc")
    fun getEventsOfTimetableDuringSync(timetableId: String, fromMs: Long, toMs: Long): List<EventItem>

    @Query("select * from events where `from` < :toMs and `to` > :fromMs AND hidden = 0 order by `from` asc")
    fun getEventsOfAllTimetablesDuringSync(fromMs: Long, toMs: Long): List<EventItem>

    @Query("select * from events where `from` < :toMs and `to` > :fromMs and timetableId in (:timetableIds) AND hidden = 0 order by `from` asc")
    fun getEventsOfTimetablesDuringSync(timetableIds: List<String>, fromMs: Long, toMs: Long): List<EventItem>


    @Query("SELECT * from events where type is 'CLASS' and timetableId is :timetableId and fromNumber is :fromNumber AND hidden = 0")
    fun getClassAtFromNumberSync(
        timetableId: String,
        fromNumber: Int
    ): List<EventItem>

    @Query("SELECT * from events where type is 'CLASS' and timetableId is :timetableId and fromNumber+lastNumber-1 is :toNumber AND hidden = 0")
    fun getClassAtToNumberSync(
        timetableId: String,
        toNumber: Int
    ): List<EventItem>


    @Query("DELETE from events where subjectId in (:ids)")
    fun deleteEventsFromSubjectsSync(ids: List<String>)

    @Query("delete from events where id in (:ids)")
    fun deleteEventsInIdsSync(ids: List<String>)
    @Query("UPDATE events SET hidden = 1 WHERE id IN (:ids) AND hidden = 0")
    fun hideEventsInIdsSync(ids: List<String>): Int

    @Query("UPDATE events SET hidden = :hidden WHERE id IN (:ids)")
    fun setHiddenSync(ids: List<String>, hidden: Int): Int

    @Query("SELECT * FROM events WHERE timetableId = :table AND source = 'EAS_IMPORT' AND type = 'CLASS' AND hidden != 0 ORDER BY `from`")
    fun hiddenTeachingClasses(table: String): LiveData<List<EventItem>>

    @Query("UPDATE events SET hidden = 0 WHERE id = :id")
    fun unhideEventSync(id: String): Int

    @Query("SELECT * FROM events WHERE id IN (:ids)")
    fun getEventsInIdsIncludingHiddenSync(ids: List<String>): List<EventItem>

    @Insert
    fun addEvents(data:List<EventItem>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertEventSync(event: EventItem)

    @Update
    fun updateEventSync(event: EventItem)

    @Update
    fun updateEventsSync(events: List<EventItem>)

    /**
     * 将某课表的所有课程时间加上offset
     */
    @Query("update events set `from` = (`from`+:offset) , `to` = (`to` + :offset) where  timetableId is :timetableId and type is 'CLASS' AND hidden = 0")
    fun updateClassesAddOffset(timetableId: String, offset: Long)


    @Query("SELECT * FROM events WHERE name LIKE '%' || :keyword || '%' AND hidden = 0 ORDER BY `from` DESC LIMIT 50")
    fun searchEventsByNameSync(keyword: String): List<EventItem>

    @Query("SELECT * FROM events WHERE name LIKE '%' || :keyword || '%' AND timetableId IN (:timetableIds) AND hidden = 0 ORDER BY `from` DESC LIMIT 50")
    fun searchEventsByNameInTimetablesSync(keyword: String, timetableIds: List<String>): List<EventItem>

    @Query("delete from events")
    fun clear()
}
