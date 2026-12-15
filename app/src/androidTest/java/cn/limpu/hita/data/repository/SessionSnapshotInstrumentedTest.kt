package cn.limpu.hita.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.EasCredentialStore
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionSnapshotInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    // A different coordination instance simulates reopening the same encrypted data after process death.
    private fun reopen(context: Context) = EasPreferenceSource(object : ContextWrapper(context) {
        private val coordination = object : SharedPreferences by context.getSharedPreferences(
            "eas_query_coordination", MODE_PRIVATE,
        ) {}
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            if (name == "eas_query_coordination") coordination else super.getSharedPreferences(name, mode)
    })

    @Test fun shenzhen332EncryptedFieldsSurviveUpgradeRenewalAndReopen() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val prefs = requireNotNull(cn.limpu.hita.data.source.preference.openEncryptedPrefs(context, "local_eas_token_secure_v2"))
            assertTrue(prefs.edit()
                .putBoolean("eas_token_migration_complete", true)
                .putString("campus", "SHENZHEN")
                .putString("stutype", "1")
                .putString("username", "alias")
                .putString("stuId", "student")
                .putString("accessToken", "api-332")
                .putString("refreshToken", "refresh-332")
                .putString("cookies", """{"JSESSIONID":"api-cookie"}""")
                .putString("webCookies", """{"SESSION":"web-cookie"}""")
                .putLong("sessionGeneration", 211L)
                .commit())
            val source = EasPreferenceSource(context)
            val token = source.getEasToken()
            assertEquals("api-332", token.accessToken)
            assertEquals("refresh-332", token.refreshToken)
            assertEquals("api-cookie", token.cookies["JSESSIONID"])
            assertTrue(token.hasShenzhenWebSession())
            token.accessToken = "renewed"
            token.refreshToken = "renewed-refresh"
            token.cookies["JSESSIONID"] = "renewed-cookie"
            assertTrue(source.saveEasToken(token))
            val reopened = reopen(context)
            assertTrue(source.querySessionState !== reopened.querySessionState)
            val restored = reopened.getEasToken()
            assertEquals("alias", restored.username)
            assertEquals(211L, restored.sessionGeneration)
            assertEquals("renewed", restored.accessToken)
            assertEquals("renewed-refresh", restored.refreshToken)
            assertEquals("renewed-cookie", restored.cookies["JSESSIONID"])
            assertEquals("web-cookie", restored.webCookies["SESSION"])
        }
    }

    @Test fun mutationsOfInputsAndResultsDoNotReachOtherReadersOrDisk() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val first = EasPreferenceSource(context)
            val second = EasPreferenceSource(context)
            val original = BackgroundTermConsumerHarness.account().apply {
                password = "not-persisted"
                webCookies["SESSION"] = "original"
                name = "initial"
                electronicExpToken = "fixture"
            }
            first.saveEasToken(original)
            original.cookies.clear()
            original.name = "changed"
            first.getEasToken().webCookies.clear()
            for (reader in listOf(second, reopen(context))) {
                val loaded = reader.getEasToken()
                assertEquals("initial", loaded.name)
                assertEquals("fixture", loaded.electronicExpToken)
                assertEquals("original", loaded.webCookies["SESSION"])
                assertEquals("local-fixture", loaded.cookies["JSESSIONID"])
                assertNull(loaded.password)
                assertEquals("", loaded.grade)
            }
        }
    }

    @Test fun unchangedSaveLeavesCiphertextAloneAndCookieRefreshOnlyChangesOneField() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val first = EasPreferenceSource(context)
            val raw = context.getSharedPreferences("local_eas_token_secure_v2", Context.MODE_PRIVATE)
            val token = BackgroundTermConsumerHarness.account()
            first.saveEasToken(token)
            val before = raw.all
            assertTrue(before.isNotEmpty())
            first.saveEasToken(first.getEasToken())
            assertTrue(before == raw.all)
            token.cookies["JSESSIONID"] = "rotated"
            EasPreferenceSource(context).saveEasToken(token)
            val after = raw.all
            assertEquals(1, (after.keys + before.keys).count { before[it] != after[it] })
            assertEquals("rotated", first.getEasToken().cookies["JSESSIONID"])
            assertEquals("rotated", reopen(context).getEasToken().cookies["JSESSIONID"])
        }
    }

    @Test fun replacingAndClearingTheAccountInvalidatesAllHandles() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val first = EasPreferenceSource(context)
            val second = EasPreferenceSource(context)
            first.saveEasToken(BackgroundTermConsumerHarness.account().apply {
                accessToken = "old"
                refreshToken = "old-refresh"
                webCookies["SESSION"] = "old-session"
                major = "old-major"
            })
            second.saveEasToken(BackgroundTermConsumerHarness.account("other", 902L).apply {
                campus = EASToken.Campus.WEIHAI
                stutype = EASToken.TYPE.GRAD
                grade = "2025"
            })
            for (reader in listOf(first, reopen(context))) {
                val loaded = reader.getEasToken()
                assertEquals(EASToken.Campus.WEIHAI, loaded.campus)
                assertEquals(EASToken.TYPE.GRAD, loaded.stutype)
                assertEquals("2025", loaded.grade)
                assertEquals("other", loaded.stuId)
                assertEquals(902L, loaded.sessionGeneration)
                assertNull(loaded.major)
                assertNull(loaded.accessToken)
                assertNull(loaded.refreshToken)
                assertTrue(loaded.webCookies.isEmpty())
            }
            first.clearEasToken()
            assertFalse(second.querySessionState.current().loggedIn)
            assertFalse(second.getEasToken().isLogin())
            assertFalse(reopen(context).getEasToken().isLogin())
        }
    }

    @Test fun temporarilyUnavailableCredentialFileSurvivesUntilTheNextOpen() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val campus = EASToken.Campus.SHENZHEN
            val credentials = "local_eas_credentials"
            EasCredentialStore(context).save(campus, "fixture", "test-secret")
            val original = context.getSharedPreferences(credentials, Context.MODE_PRIVATE).all
            assertTrue(original.isNotEmpty())
            val unavailable = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                    if (name == credentials) throw IllegalStateException("simulate locked preferences")
                    return super.getSharedPreferences(name, mode)
                }
            }
            val fallback = EasCredentialStore(unavailable)
            assertNull(fallback.get(campus))
            fallback.save(campus, "temporary", "transient-secret")
            assertFalse(fallback.migrateLegacyIfNeeded(EasPreferenceSource(context)))
            assertEquals(original, context.getSharedPreferences(credentials, Context.MODE_PRIVATE).all)
            val reopened = EasCredentialStore(context)
            assertEquals("test-secret", reopened.get(campus)?.password)
            assertNull(reopened.get(campus, "temporary"))
        }
    }

    @Test fun unreadableEncryptedLegacyIsNotReplacedByAnEmptyMigration() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val old = context.getSharedPreferences("local_eas_token", Context.MODE_PRIVATE)
            val key = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
            old.edit().putString(key, "malformed-keyset").commit()
            val first = EasPreferenceSource(context)
            assertFalse(first.getEasToken().isLogin())
            assertFalse(first.saveEasToken(first.getEasToken()))
            assertFalse(first.querySessionState.storage.contains("discard_unavailable_session"))
            assertEquals("malformed-keyset", old.getString(key, null))
            // Simulate successful recovery of the old preferences on the next open.
            old.edit().clear().putString("username", "legacy-fixture").commit()
            assertEquals("legacy-fixture", reopen(context).getEasToken().username)
        }
    }

    @Test fun logoutWithACorruptEntryDoesNotBlockTheNextLogin() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val source = EasPreferenceSource(context)
            source.saveEasToken(BackgroundTermConsumerHarness.account())
            context.getSharedPreferences("local_eas_token_secure_v2", Context.MODE_PRIVATE)
                .edit().putString("invalid-raw-entry", "unreadable").commit()
            source.clearEasToken()
            assertFalse(source.getEasToken().isLogin())
            val next = reopen(context)
            assertFalse(next.getEasToken().isLogin())
            next.saveEasToken(BackgroundTermConsumerHarness.account().apply { username = "new" })
            assertEquals("new", reopen(context).getEasToken().username)
        }
    }

    @Test fun pendingDiscardNeverReopensAnOldLogin() {
        BackgroundTermConsumerHarness.IsolatedApplication(target).use { context ->
            val first = EasPreferenceSource(context)
            first.saveEasToken(BackgroundTermConsumerHarness.account())
            first.querySessionState.storage.edit().putBoolean("discard_unavailable_session", true).commit()
            assertFalse(reopen(context).getEasToken().isLogin())
            assertFalse(first.querySessionState.storage.contains("discard_unavailable_session"))
            assertFalse(reopen(context).getEasToken().isLogin())
        }
    }
}
