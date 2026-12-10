package cn.limpu.hita.data.repository

import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.Timetable

/** Persistence port for ordinary event/course edits; platform refresh belongs to the caller. */
interface TimetableWriteStore {
    /** Use the repository's existing queue so reads and writes retain their ordering. */
    fun enqueueWrite(block: () -> Unit)

    /** Runs on a worker thread. False means empty input or a missing timetable for a schedule edit. */
    fun writeSync(operation: TimetableWriteOperation): Boolean

    /** Guard immediately before persistence; locking stores override to check after acquiring locks. */
    fun writeSync(operation: TimetableWriteOperation, beforeWrite: () -> Unit): Boolean {
        beforeWrite()
        return writeSync(operation)
    }
}

internal class TeachingOccurrenceChangedException : IllegalArgumentException()

sealed interface TimetableWriteOperation {
    data class Add(val result: ScheduleEventCreator.Result, val subject: TermSubject?) : TimetableWriteOperation
    data class SetTeachingVisibility(val eventIds: List<String>, val hidden: Boolean) : TimetableWriteOperation
    data class CopyAsPersonal(val eventId: String) : TimetableWriteOperation
    data class ReplaceTeachingOccurrence(val expected: EventItem, val edited: EventItem) : TimetableWriteOperation
    data class Update(val events: List<EventItem>) : TimetableWriteOperation
    data class Delete(val eventIds: List<String>, val receiptId: String? = null) : TimetableWriteOperation
    data class DeleteSubjects(val subjects: List<TermSubject>) : TimetableWriteOperation
    data class RestoreVersion(val timetableId: String, val versionId: String, val expectedRevision: Long) : TimetableWriteOperation
    data class RestoreDeleted(val timetableId: String, val historyId: String) : TimetableWriteOperation
    data class ChangeStartDate(val timetable: Timetable, val startTime: Long) : TimetableWriteOperation
    data class ChangeStructure(
        val timetable: Timetable,
        val period: TimePeriodInDay,
        val position: Int,
    ) : TimetableWriteOperation
}
