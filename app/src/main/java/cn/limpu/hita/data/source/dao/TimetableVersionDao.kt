package cn.limpu.hita.data.source.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import cn.limpu.hita.data.model.timetable.TimetableVersionEntity
import cn.limpu.hita.data.model.timetable.TimetableVersionSummary
import cn.limpu.hita.data.model.timetable.TimetableSourceBaselineEntity

@Dao
interface TimetableVersionDao {
    @Query("SELECT id,revision,committedAt,reason,restoredFrom,fingerprint FROM timetable_version WHERE ownerKey=:owner AND timetableId=:table ORDER BY revision DESC")
    fun summaries(owner: String, table: String): List<TimetableVersionSummary>
    @Query("SELECT * FROM timetable_version WHERE ownerKey=:owner AND timetableId=:table AND id=:id")
    fun get(owner: String, table: String, id: String): TimetableVersionEntity?
    @Query("UPDATE timetable_version SET payload=:payload, fingerprint=:fingerprint WHERE id=:id")
    fun normalize(id: String, payload: String, fingerprint: String)
    @Query("DELETE FROM timetable_version WHERE id=:id") fun delete(id: String)
    @Insert fun insert(version: TimetableVersionEntity)
    @Query("DELETE FROM timetable_version WHERE ownerKey=:owner AND timetableId=:table AND id NOT IN (SELECT id FROM timetable_version WHERE ownerKey=:owner AND timetableId=:table ORDER BY revision DESC LIMIT 5)")
    fun trim(owner: String, table: String)
    @Query("DELETE FROM timetable_version WHERE timetableId NOT IN (SELECT id FROM timetable)")
    fun pruneDeletedTables()
    @Query("DELETE FROM timetable_source_baseline WHERE timetableId NOT IN (SELECT id FROM timetable)")
    fun pruneDeletedSources()
    @Query("SELECT * FROM timetable_source_baseline WHERE ownerKey=:owner AND timetableId=:table")
    fun source(owner: String, table: String): TimetableSourceBaselineEntity?
    @Query("SELECT DISTINCT ownerKey FROM timetable_source_baseline WHERE timetableId=:table")
    fun sourceOwners(table: String): List<String>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun saveSource(state: TimetableSourceBaselineEntity)
    // 老课表可能只有版本记录，没有导入基线。删除前同时核对两处，编辑权限仍独立判断。
    @Query("""SELECT ownerKey FROM timetable_source_baseline WHERE timetableId=:table
        UNION SELECT ownerKey FROM timetable_version WHERE timetableId=:table AND ownerKey != 'local'""")
    fun removalOwners(table: String): List<String>
    @Query("DELETE FROM timetable_version WHERE timetableId IN (:ids)") fun deleteVersionsForTables(ids: List<String>)
    @Query("DELETE FROM timetable_source_baseline WHERE timetableId IN (:ids)") fun deleteSourcesForTables(ids: List<String>)
    @Query("DELETE FROM timetable_version") fun clearVersions()
    @Query("DELETE FROM timetable_source_baseline") fun clearSources()
}
