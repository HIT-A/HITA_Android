package cn.limpu.hita.ui.main

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.AutoImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainStartupCoordinatorTest {
    private class Settings : MainStartupSettings {
        var enabled = true
        var last = 0L
        val saved = mutableListOf<Long>()
        override fun autoImportEnabled() = enabled
        override fun lastSuccessfulImport() = last
        override fun saveSuccessfulImport(time: Long) { last = time; saved += time }
    }
    private val settings = Settings()
    private var clock = 6_000_000L
    private val coordinator = MainStartupCoordinator(settings) { clock }
    private val account = MainSession("SHENZHEN:one", 1, true)

    @Test fun accountReplayAndRepeatedStartsDoNotRepeatImportAttempt() {
        assertEquals(account, coordinator.accountChanged(account, false).imports().single().session)
        repeat(3) {
            assertTrue(coordinator.accountChanged(account, false).imports().isEmpty())
            assertTrue(coordinator.start(true, 100).imports().isEmpty())
        }
    }

    @Test fun switchingAccountsAndLoggingOutThenBackInAllowFreshAttempts() {
        val first = coordinator.accountChanged(account, false).imports().single()
        val other = account.copy(key = "BENBU:two", undergraduate = false)
        val second = coordinator.accountChanged(other, false).imports().single()
        assertEquals(other, second.session)
        assertTrue(second.sequence > first.sequence)
        assertTrue(coordinator.accountChanged(MainSession(null, 3, true), false).imports().isEmpty())
        assertTrue(coordinator.start(true, 100).imports().isEmpty())
        assertEquals(other, coordinator.accountChanged(other, false).imports().single().session)
    }

    @Test fun timeAndCookieReplaysDoNotRestartImportUntilExplicitRelogin() {
        for (result in listOf(AutoImportResult.SUCCESS, AutoImportResult.FAILED)) {
            val next = account.copy(key = "SHENZHEN:$result")
            settings.last = 0
            val request = coordinator.accountChanged(next, false).imports().single()
            coordinator.importFinished(request, result)
            repeat(3) {
                clock += 20 * 60 * 1000L
                assertTrue(coordinator.start(true, 100).imports().isEmpty())
                assertTrue(coordinator.accountChanged(next, false).imports().isEmpty())
            }
            coordinator.reloginSucceeded()
            assertEquals(next, coordinator.start(true, 100).imports().single().session)
        }
    }

    @Test fun futureSuccessTimestampDoesNotBlockStartupAfterClockCorrection() {
        settings.last = clock + 1000
        assertEquals(account, coordinator.accountChanged(account, false).imports().single().session)
    }

    @Test fun onlyCurrentSuccessfulImportRecordsCompletionTimeOnce() {
        val request = coordinator.accountChanged(account, false).imports().single()
        clock += 1234
        assertFalse(coordinator.importFinished(request, AutoImportResult.SUCCESS))
        assertEquals(listOf(clock), settings.saved)
        clock += 1234
        assertFalse(coordinator.importFinished(request, AutoImportResult.SUCCESS))
        assertEquals(1, settings.saved.size)
    }

    @Test fun failureAndDeduplicatedImportDoNotWriteSuccessOrRetryOnSameStart() {
        listOf(AutoImportResult.FAILED, AutoImportResult.SKIPPED_IN_PROGRESS).forEachIndexed { index, result ->
            val next = account.copy(key = "SHENZHEN:failure$index")
            val request = coordinator.accountChanged(next, false).imports().single()
            assertFalse(coordinator.importFinished(request, result))
            assertTrue(settings.saved.isEmpty())
            assertTrue(coordinator.start(true, 100).imports().isEmpty())
            assertTrue(coordinator.accountChanged(next, false).imports().isEmpty())
        }
    }

    @Test fun tenMinuteImportBoundaryIsInclusiveAndSuppressionDoesNotConsumeAttempt() {
        settings.last = clock - 600_000 + 1
        assertTrue(coordinator.accountChanged(account, false).imports().isEmpty())
        clock++
        assertEquals(account, coordinator.start(true, 100).imports().single().session)
        assertTrue(coordinator.start(true, 100).imports().isEmpty())
    }

    @Test fun disabledSettingDoesNotConsumeLaterEnabledImport() {
        settings.enabled = false
        assertTrue(coordinator.accountChanged(account, false).imports().isEmpty())
        settings.enabled = true
        assertEquals(account, coordinator.start(false, 100).imports().single().session)
    }

    @Test fun updateCheckRequiresStrictlyMoreThanFiveMinutesForLocalUser() {
        assertEquals(listOf(MainStartupAction.CheckUpdate(100)), coordinator.start(true, 100))
        clock += 300_000
        assertTrue(coordinator.start(true, 101).isEmpty())
        clock++
        assertEquals(listOf(MainStartupAction.CheckUpdate(102)), coordinator.start(true, 102))
    }

    @Test fun startsWithoutLocalUserPreserveUnthrottledUpdateChecks() {
        repeat(3) { assertEquals(listOf(MainStartupAction.CheckUpdate(100)), coordinator.start(false, 100)) }
        assertEquals(listOf(MainStartupAction.CheckUpdate(101)), coordinator.start(true, 101))
        assertTrue(coordinator.start(false, 102).isEmpty())
    }

    @Test fun interruptedUpdateCanRetryOnTheNextHostWithoutWaitingFiveMinutes() {
        assertEquals(listOf(MainStartupAction.CheckUpdate(100)), coordinator.start(true, 100))
        assertTrue(coordinator.start(true, 100).isEmpty())
        coordinator.retryInterruptedUpdate()
        assertEquals(listOf(MainStartupAction.CheckUpdate(100)), coordinator.start(true, 100))
    }

    @Test fun blogSyncRunsOnFirstAppearanceAndAgainOnlyAfterBecomingHidden() {
        settings.enabled = false
        assertTrue(coordinator.accountChanged(account, false).isEmpty())
        assertEquals(listOf(MainStartupAction.SyncBlog), coordinator.accountChanged(account, true))
        assertTrue(coordinator.accountChanged(account, true).isEmpty())
        assertTrue(coordinator.accountChanged(account.copy(key = "BENBU:two"), true).isEmpty())
        assertTrue(coordinator.accountChanged(MainSession(null, 2, true), false).isEmpty())
        assertEquals(listOf(MainStartupAction.SyncBlog), coordinator.accountChanged(account, true))
    }

    @Test fun oldImportCannotPersistSuccessOrPromptAfterAccountSwitchOrLogout() {
        val first = coordinator.accountChanged(account, false).imports().single()
        val other = account.copy(key = "WEIHAI:two")
        val second = coordinator.accountChanged(other, false).imports().single()
        assertFalse(coordinator.importFinished(first, AutoImportResult.SUCCESS))
        assertFalse(coordinator.importFinished(first, AutoImportResult.NOT_LOGGED_IN))
        coordinator.accountChanged(MainSession(null, 4, true), false)
        assertFalse(coordinator.importFinished(second, AutoImportResult.SUCCESS))
        assertFalse(coordinator.importFinished(second, AutoImportResult.NOT_LOGGED_IN))
        assertTrue(settings.saved.isEmpty())
    }

    @Test fun generationChangeInvalidatesOldImportWithoutRepeatingSameAccountAttempt() {
        val request = coordinator.accountChanged(account, false).imports().single()
        assertTrue(coordinator.accountChanged(account.copy(generation = 2), false).imports().isEmpty())
        assertFalse(coordinator.importFinished(request, AutoImportResult.SUCCESS))
        assertFalse(coordinator.importFinished(request, AutoImportResult.NOT_LOGGED_IN))
        assertTrue(settings.saved.isEmpty())
    }

    @Test fun nonExpiryResultsDoNotConsumeTheSilentRenewalBudget() {
        val request = coordinator.accountChanged(account, false).imports().single()
        // A successful or merely failed import must leave the one-shot renewal offer intact.
        assertFalse(coordinator.silentRenewalNeeded(request, AutoImportResult.SUCCESS))
        assertFalse(coordinator.silentRenewalNeeded(request, AutoImportResult.FAILED))
        assertFalse(coordinator.silentRenewalNeeded(request, AutoImportResult.SKIPPED_IN_PROGRESS))
        assertTrue(coordinator.silentRenewalNeeded(request, AutoImportResult.NOT_LOGGED_IN))
        // Merely answering the question keeps the budget; only reaching a live host spends it.
        assertTrue(coordinator.silentRenewalNeeded(request, AutoImportResult.NOT_LOGGED_IN))
    }

    @Test fun sessionExpiryOffersSilentRenewalOnceThenPromptsOnlyAfterItFails() {
        val request = coordinator.accountChanged(account, false).imports().single()
        // The first expiry asks the host for one silent renewal instead of prompting at once.
        assertTrue(coordinator.silentRenewalNeeded(request, AutoImportResult.NOT_LOGGED_IN))
        coordinator.silentRenewalConsumed()
        // Budget spent: a repeated expiry must not loop through renew -> import -> renew.
        assertFalse(coordinator.silentRenewalNeeded(request, AutoImportResult.NOT_LOGGED_IN))
        // The original notification is still delivered exactly once after renewal failed.
        assertTrue(coordinator.importFinished(request, AutoImportResult.NOT_LOGGED_IN))
        assertFalse(coordinator.importFinished(request, AutoImportResult.NOT_LOGGED_IN))
    }

    @Test fun successfulSilentRenewalSchedulesAFreshImportAndSkipsThePrompt() {
        val request = coordinator.accountChanged(account, false).imports().single()
        assertTrue(coordinator.silentRenewalNeeded(request, AutoImportResult.NOT_LOGGED_IN))
        coordinator.silentRenewalConsumed()
        // Cookie refresh keeps the account but bumps the generation.
        coordinator.reloginSucceeded()
        val retry = coordinator.accountChanged(account.copy(generation = 2), false).imports().single()
        assertEquals(2, retry.session.generation)
        assertFalse(coordinator.importFinished(retry, AutoImportResult.SUCCESS))
        assertEquals(listOf(clock), settings.saved)
        // The throttle still applies after a successful import: advance past the 10-minute window.
        clock += 600_001
        // Still-expired after renewal falls back to the prompt, not another silent attempt.
        val expiredRetry = coordinator.accountChanged(account.copy(key = "SHENZHEN:retry"), false).imports().single()
        assertFalse(coordinator.silentRenewalNeeded(expiredRetry, AutoImportResult.NOT_LOGGED_IN))
        assertTrue(coordinator.importFinished(expiredRetry, AutoImportResult.NOT_LOGGED_IN))
    }

    @Test fun expiredPromptIsDeliveredOnceAndCloseRejectsAllPendingAndNewWork() {
        val first = coordinator.accountChanged(account, false).imports().single()
        assertTrue(coordinator.importFinished(first, AutoImportResult.NOT_LOGGED_IN))
        assertFalse(coordinator.importFinished(first, AutoImportResult.NOT_LOGGED_IN))
        assertTrue(settings.saved.isEmpty())
        coordinator.reloginSucceeded()
        val second = coordinator.accountChanged(account.copy(key = "SHENZHEN:two"), true).imports().single()
        coordinator.close()
        assertFalse(coordinator.importFinished(second, AutoImportResult.SUCCESS))
        assertFalse(coordinator.importFinished(second, AutoImportResult.NOT_LOGGED_IN))
        assertTrue(coordinator.start(true, 100).isEmpty())
        assertTrue(coordinator.accountChanged(account, true).isEmpty())
        assertTrue(settings.saved.isEmpty())
    }

    @Test fun sessionSnapshotRetainsIdentityAndStudyTypeWithoutHoldingMutableToken() {
        val token = EASToken().apply {
            campus = EASToken.Campus.BENBU; username = "account"; accessToken = "session"
            sessionGeneration = 7; stutype = EASToken.TYPE.GRAD
        }
        val snapshot = MainSession.from(token)
        token.username = "other"; token.accessToken = null; token.stutype = EASToken.TYPE.UNDERGRAD
        assertEquals(MainSession("BENBU:account", 7, false), snapshot)
        assertEquals(null, MainSession.from(token).key)
    }

    @Test fun successfulReloginBypassesRecentImportThrottleExactlyOnce() {
        settings.last = clock - 1_000
        assertTrue(coordinator.accountChanged(account, false).imports().isEmpty())
        coordinator.reloginSucceeded()
        val renewed = account.copy(generation = 2)
        val request = coordinator.accountChanged(renewed, false).imports().single()
        assertEquals(renewed, request.session)
        assertTrue(coordinator.start(true, 100).imports().isEmpty())
        coordinator.importFinished(request, AutoImportResult.SUCCESS)
        assertEquals(listOf(clock), settings.saved)
        assertTrue(coordinator.start(true, 100).imports().isEmpty())
    }

    @Test fun reloginDoesNotOverrideDisabledAutoImportOrRefillRenewalBudget() {
        val request = coordinator.accountChanged(account, false).imports().single()
        coordinator.silentRenewalConsumed()
        settings.enabled = false
        coordinator.reloginSucceeded()
        val renewed = account.copy(generation = 2)
        assertTrue(coordinator.accountChanged(renewed, false).imports().isEmpty())
        settings.enabled = true
        val retry = coordinator.start(true, 100).imports().single()
        assertFalse(coordinator.silentRenewalNeeded(retry, AutoImportResult.NOT_LOGGED_IN))
        assertFalse(coordinator.importFinished(request, AutoImportResult.NOT_LOGGED_IN))
        assertTrue(coordinator.importFinished(retry, AutoImportResult.NOT_LOGGED_IN))
    }

    @Test fun logoutClearsPendingPostLoginImportBypass() {
        settings.last = clock
        coordinator.accountChanged(account, false)
        coordinator.reloginSucceeded()
        coordinator.accountChanged(MainSession(null, 2, true), false)
        assertTrue(coordinator.accountChanged(account.copy(generation = 3), false).imports().isEmpty())
    }

    private fun List<MainStartupAction>.imports() = filterIsInstance<MainStartupAction.Import>()
}
