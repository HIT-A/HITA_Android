package com.limpu.hitauser.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limpu.hitauser.data.model.UserLocal
import com.limpu.hitauser.data.model.UserProfile
import com.limpu.hitauser.testing.ObservedValues
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class UserDatabaseInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val queries = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())

    @After
    fun stopRoomExecutor() {
        queries.shutdown()
        assertTrue("Room executor did not stop", queries.awaitTermination(10, TimeUnit.SECONDS))
    }

    private fun withDatabase(builder: RoomDatabase.Builder<UserDatabase>, test: (UserDatabase) -> Unit) {
        val database = builder.setQueryExecutor(queries).build()
        try {
            test(database)
        } finally {
            try {
                // Removing a LiveData observer does not join an already scheduled Room refresh.
                // Check on the serial worker itself so a refresh queued by an earlier task is
                // also drained before close() cancels Room's coroutine scope.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                do {
                    val remaining = deadline - System.nanoTime()
                    check(remaining > 0) { "Room queries did not finish before close" }
                    val idle = queries.submit<Boolean> { queries.queue.isEmpty() }
                } while (!idle.get(remaining, TimeUnit.NANOSECONDS))
            } finally {
                database.close()
            }
        }
    }

    @Test
    fun batchInsertReplaceAndClearDeliverRealRoomUpdatesWithoutCrossUserLoss() {
        withDatabase(Room.inMemoryDatabaseBuilder(context, UserDatabase::class.java)) { database ->
            val dao = database.userProfileDao()
            ObservedValues(dao.queryProfile("first")).use { first ->
                ObservedValues(dao.queryProfile("second")).use { second ->
                    assertNull(first.next())
                    assertNull(second.next())
                    val original = sampleProfile("first")
                    val other = sampleProfile("second").apply { gender = null }
                    dao.saveProfiles(listOf(original, other))
                    assertProfile(original, requireNotNull(first.awaitMatching { it != null }))
                    assertProfile(other, requireNotNull(second.awaitMatching { it != null }))
                    val replacement = sampleProfile("first").apply { nickname = "replacement"; gender = UserLocal.GENDER.OTHER }
                    dao.saveProfile(replacement)
                    assertProfile(replacement, requireNotNull(first.awaitMatching { it?.nickname == "replacement" }))
                    ObservedValues(dao.queryProfile("second")).use { reread ->
                        assertProfile(other, requireNotNull(reread.next()))
                    }
                    dao.clearTable()
                    assertNull(first.awaitMatching { it == null })
                    assertNull(second.awaitMatching { it == null })
                }
            }
        }
    }

    @Test
    fun profilePersistsAcrossClosingAndReopeningAnActualDiskDatabase() {
        val name = "user-contract-${UUID.randomUUID()}.db"
        try {
            val expected = sampleProfile("persistent").apply { gender = UserLocal.GENDER.FEMALE }
            withDatabase(Room.databaseBuilder(context, UserDatabase::class.java, name)) { database ->
                database.userProfileDao().saveProfile(expected)
            }
            assertTrue(context.getDatabasePath(name).isFile)
            withDatabase(Room.databaseBuilder(context, UserDatabase::class.java, name)) { database ->
                ObservedValues(database.userProfileDao().queryProfile(expected.id)).use {
                    assertProfile(expected, requireNotNull(it.next()))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun sampleProfile(identifier: String) = UserProfile().apply {
        id = identifier; username = "student-$identifier"; nickname = "同学"
        gender = UserLocal.GENDER.MALE; signature = "signature"; avatar = "fixture-avatar"
        school = "威海"; studentId = "2026002"; followed = true; fansNum = 7; followingNum = 11
    }

    private fun assertProfile(expected: UserProfile, actual: UserProfile) {
        assertEquals(expected.id, actual.id)
        assertEquals(expected.username, actual.username)
        assertEquals(expected.nickname, actual.nickname)
        assertEquals(expected.gender, actual.gender)
        assertEquals(expected.signature, actual.signature)
        assertEquals(expected.avatar, actual.avatar)
        assertEquals(expected.school, actual.school)
        assertEquals(expected.studentId, actual.studentId)
        assertEquals(expected.followed, actual.followed)
        assertEquals(expected.fansNum, actual.fansNum)
        assertEquals(expected.followingNum, actual.followingNum)
    }
}
