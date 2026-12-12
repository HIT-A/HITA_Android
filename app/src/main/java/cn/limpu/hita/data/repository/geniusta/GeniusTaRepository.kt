package cn.limpu.hita.data.repository.geniusta

import android.app.Application
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import cn.limpu.hita.data.model.homework.ImportedTodo
import cn.limpu.hita.data.source.preference.GeniusTaPreferenceSource
import cn.limpu.hita.data.source.preference.TodoLoginCredential
import cn.limpu.hita.data.source.preference.TodoLoginProvider
import cn.limpu.hita.data.source.preference.TodoPlatformCredentialStore
import cn.limpu.hita.data.source.web.atrust.ShenzhenATrustGate
import cn.limpu.hita.data.source.web.geniusta.GeniusTaAuthenticationException
import cn.limpu.hita.data.source.web.geniusta.GeniusTaConnection
import cn.limpu.hita.data.source.web.geniusta.GeniusTaCourseAccessException
import cn.limpu.hita.data.source.web.geniusta.GeniusTaInvalidResponseException
import cn.limpu.hita.data.source.web.geniusta.GeniusTaNetworkException
import cn.limpu.hita.data.source.web.geniusta.GeniusTaWebSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

public enum class GeniusTaError { AUTHENTICATION, NETWORK, STORAGE, INVALID_RESPONSE, COURSE_ACCESS, PARTIAL }

/** Safe to display without exposing request URLs, identity, or the response body. */
enum class GeniusTaStep { LOGIN, IDENTITY, COURSES, ASSIGNMENTS }

public data class GeniusTaState(
    /** A known current (possibly expired) account; a deliberate local disconnect hides it. */
    val accountId: String? = null,
    val tasks: List<ImportedTodo> = emptyList(),
    val ready: Boolean = false,
    val syncing: Boolean = false,
    val needsLogin: Boolean = false,
    val error: GeniusTaError? = null,
    val failedAt: GeniusTaStep? = null,
)

@Singleton
class GeniusTaRepository internal constructor(
    private val store: GeniusTaStore,
    private val source: GeniusTaWebSource,
    private val publicationDispatcher: CoroutineDispatcher,
    // 仅用于登录前确认内置 aTrust 通道；JVM 单测不传，跳过该步骤。
    private val application: Application? = null,
) {
    @Inject constructor(application: Application) : this(
        GeniusTaPreferenceSource(application).let { GeniusTaStore(it::read, it::write) },
        GeniusTaWebSource(),
        Dispatchers.Main.immediate,
        application,
    )

    private val mutex = Mutex()
    private val refreshMutex = Mutex()
    @Volatile private var lastRefresh: Pair<String, Long>? = null
    /** Disk and publication are serialized; network reads never hold the mutex. */
    @Volatile private var generation = 0L
    private var pendingChange: SessionChange? = null
    private var current = GeniusTaState()
    private val mutableState = MutableLiveData(current)
    val state: LiveData<GeniusTaState> = mutableState

    suspend fun reload(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val snapshot = loadSnapshot()
                if (!current.syncing) publish(snapshot.toState())
                true
            } catch (_: GeniusTaStorageException) {
                publish(current.copy(ready = true, error = GeniusTaError.STORAGE))
                false
            }
        }
    }

    /** Success means the verified account is connected. The task read may still have a retryable error. */
    suspend fun connect(username: String, password: String, expectedAccountId: String? = null): Boolean =
        synchronize(Credentials(username, password, expectedAccountId))

    /** Background recovery may only replace the same expired connection, never wake a disconnected one. */
    suspend fun reconnect(username: String, password: String, expectedAccountId: String): Boolean =
        synchronize(Credentials(username, password, expectedAccountId), recovering = true)

    suspend fun refresh(): Boolean = synchronize(null)

    /** Both Today and the task board keep one active account and reuse its encrypted snapshot. */
    internal suspend fun refreshActiveAccount(credentials: TodoPlatformCredentialStore, force: Boolean = false) =
        refreshActiveAccount(force) { credentials.read(TodoLoginProvider.GENIUSTA) }

    internal suspend fun refreshActiveAccount(force: Boolean = false, readSaved: suspend () -> TodoLoginCredential?) {
        refreshMutex.withLock {
            val before = state.value
            if ((before?.ready != true || before.error == GeniusTaError.STORAGE) && !reload()) return
            val active = state.value ?: return
            val accountId = active.accountId ?: return
            if (active.syncing) return
            // Do not repeatedly submit a rejected saved password when switching between tabs.
            if (active.needsLogin && active.error == GeniusTaError.AUTHENTICATION && !force) return
            val now = System.nanoTime()
            if (!force && lastRefresh?.let { it.first == accountId && now - it.second < AUTO_REFRESH_INTERVAL_NS } == true) return
            if (!active.needsLogin && refresh()) return
            val after = state.value ?: return
            if (after.accountId != accountId || !after.needsLogin ||
                (after.error != null && after.error != GeniusTaError.AUTHENTICATION)
            ) return
            val saved = readSaved()?.takeIf { it.accountId == accountId } ?: return
            reconnect(saved.username, saved.password, accountId)
        }
    }

    suspend fun disconnect(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            generation++
            lastRefresh = null
            pendingChange = SessionChange.DISCONNECT
            var error: GeniusTaError? = null
            try {
                loadSnapshot()
                true
            } catch (_: GeniusTaStorageException) {
                error = GeniusTaError.STORAGE
                false
            } finally {
                // Even a failed commit hides the account until the durable change can be retried.
                publish(GeniusTaState(ready = true, needsLogin = true, error = error))
            }
        }
    }

    suspend fun setCompleted(accountId: String, id: String, completed: Boolean): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (current.accountId != accountId) return@withLock false
            try {
                loadSnapshot() // Retry any pending session change before committing completion.
                val snapshot = store.setCompleted(accountId, id, completed) ?: return@withLock false
                publish(snapshot.toState(syncing = current.syncing, error = current.error, failedAt = current.failedAt))
                true
            } catch (_: GeniusTaStorageException) {
                publish(current.copy(error = GeniusTaError.STORAGE))
                false
            }
        }
    }

    private suspend fun synchronize(credentials: Credentials?, recovering: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val expectedAccountId = credentials?.expectedAccountId
        var token: Long? = null
        var verified: GeniusTaConnection? = null
        var step = GeniusTaStep.LOGIN
        try {
            val existing = mutex.withLock {
                try {
                    if (recovering) {
                        if (current.syncing) return@withContext false
                        val snapshot = loadSnapshot()
                        if (snapshot.activeAccountId != requireNotNull(expectedAccountId) ||
                            snapshot.session?.expired() == false
                        ) return@withContext false
                        token = ++generation
                        publish(snapshot.toState(syncing = true))
                        null
                    } else if (credentials != null) {
                        token = ++generation
                        publish(GeniusTaState(ready = true, syncing = true))
                        coroutineContext.ensureActive()
                        // Retry a failed user disconnect before the replacement can retire any active session.
                        if (pendingChange == SessionChange.DISCONNECT) loadSnapshot()
                        lastRefresh = null
                        pendingChange = SessionChange.REPLACE
                        loadSnapshot()
                        null
                    } else {
                        // A refresh cannot supersede explicit login or background recovery.
                        if (current.syncing && (current.accountId == null || current.needsLogin)) return@withContext false
                        val snapshot = loadSnapshot()
                        if (snapshot.disconnected) {
                            publish(snapshot.toState())
                            return@withContext false
                        }
                        val accountId = snapshot.activeAccountId
                        val session = snapshot.session
                        if (accountId == null || session == null) {
                            publish(snapshot.toState(error = GeniusTaError.AUTHENTICATION))
                            return@withContext false
                        }
                        token = ++generation
                        publish(snapshot.toState(syncing = true))
                        GeniusTaConnection(accountId, session)
                    }
                } catch (_: GeniusTaStorageException) {
                    publish(current.copy(ready = true, syncing = false, needsLogin = current.needsLogin || credentials != null, error = GeniusTaError.STORAGE))
                    return@withContext false
                }
            }

            val context = coroutineContext
            val checkActive = {
                context.ensureActive()
                if (token != generation) throw Superseded()
            }
            checkActive()
            val connection = existing ?: requireNotNull(credentials).let { login ->
                // 登录前先确认内置 aTrust 通道：连上后直连域可用，失败时保持原有直连行为。
                application?.let { ShenzhenATrustGate.ensureReady(it) }
                source.login(login.username, login.password)
            }
            checkActive()
            step = GeniusTaStep.IDENTITY
            source.verify(connection)
            checkActive()
            if (expectedAccountId != null && expectedAccountId != connection.accountId) {
                throw GeniusTaAuthenticationException()
            }
            verified = connection
            step = GeniusTaStep.COURSES
            val courses = source.courses(connection.session)
            checkActive()
            step = GeniusTaStep.ASSIGNMENTS
            val read = source.assignments(connection.session, courses, checkActive)
            mutex.withLock {
                checkActive()
                if (read.failedCourses.isNotEmpty()) {
                    val snapshot = store.replacePartial(connection, read.assignments, read.failedCourses)
                    lastRefresh = connection.accountId to System.nanoTime()
                    publish(snapshot.toState(error = GeniusTaError.PARTIAL, failedAt = step))
                    return@withLock credentials != null
                }
                publish(store.replace(connection, read.assignments).toState())
                lastRefresh = connection.accountId to System.nanoTime()
                true
            }
        } catch (_: Superseded) {
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val error = when (failure) {
                is GeniusTaAuthenticationException -> GeniusTaError.AUTHENTICATION
                is GeniusTaNetworkException -> GeniusTaError.NETWORK
                is GeniusTaCourseAccessException -> GeniusTaError.COURSE_ACCESS
                is GeniusTaStorageException -> GeniusTaError.STORAGE
                is GeniusTaInvalidResponseException -> GeniusTaError.INVALID_RESPONSE
                else -> throw failure
            }
            mutex.withLock {
                if (token != generation) return@withLock false
                val connected = publishFailure(error, step, connecting = credentials != null, recovering = recovering, verified = verified)
                // Two visible surfaces must not immediately repeat an unsuccessful read or a rate-limited request.
                if (error != GeniusTaError.AUTHENTICATION && error != GeniusTaError.STORAGE) {
                    current.accountId?.let { lastRefresh = it to System.nanoTime() }
                }
                connected
            }
        } finally {
            // Cancellation can also occur while acquiring the lock in the failure handler.
            if (token != null && token == generation) withContext(NonCancellable) {
                mutex.withLock {
                    if (token == generation && current.syncing) {
                        publish(current.copy(syncing = false, needsLogin = current.needsLogin || current.accountId == null))
                    }
                }
            }
        }
    }

    private suspend fun publishFailure(
        error: GeniusTaError,
        step: GeniusTaStep,
        connecting: Boolean,
        recovering: Boolean,
        verified: GeniusTaConnection?,
    ): Boolean {
        try {
            if (connecting && verified != null && !verified.session.expired() &&
                error != GeniusTaError.AUTHENTICATION && error != GeniusTaError.STORAGE
            ) {
                // auth/me proved the account. A failed course read must not discard the new login.
                store.retainVerifiedSession(verified)?.let {
                    publish(it.toState(error = error, failedAt = step))
                    return true
                }
            }
            val snapshot = when {
                connecting && !recovering && verified != null -> store.activateCached(verified.accountId)
                !connecting && error == GeniusTaError.AUTHENTICATION -> {
                    pendingChange = SessionChange.EXPIRE
                    loadSnapshot()
                }
                else -> null
            }
            publish(snapshot?.toState(error = error, failedAt = step) ?: current.copy(
                syncing = false,
                needsLogin = connecting || current.needsLogin,
                error = error,
                failedAt = step,
            ))
        } catch (_: GeniusTaStorageException) {
            publish(current.copy(syncing = false, needsLogin = true, error = GeniusTaError.STORAGE))
        }
        return false
    }

    /** If durable storage fails, retry the change instead of reusing the old session in this process. */
    private fun loadSnapshot(): GeniusTaSnapshot {
        val snapshot = when (pendingChange) {
            SessionChange.DISCONNECT -> store.disconnect()
            SessionChange.REPLACE -> store.clearForReplacement()
            SessionChange.EXPIRE -> store.expireSession()
            null -> return store.load()
        }
        pendingChange = null
        return snapshot
    }

    private fun GeniusTaSnapshot.toState(
        syncing: Boolean = false,
        error: GeniusTaError? = null,
        failedAt: GeniusTaStep? = null,
    ): GeniusTaState = GeniusTaState(
        accountId = activeAccountId,
        tasks = tasks,
        ready = true,
        syncing = syncing,
        needsLogin = disconnected || session?.expired() != false,
        error = error,
        failedAt = failedAt,
    )

    private suspend fun publish(next: GeniusTaState) {
        current = next
        withContext(NonCancellable + publicationDispatcher) { mutableState.value = next }
    }

    private companion object {
        const val AUTO_REFRESH_INTERVAL_NS = 60_000_000_000L
    }

    private enum class SessionChange { DISCONNECT, REPLACE, EXPIRE }
    private class Credentials(val username: String, val password: String, val expectedAccountId: String?)
    private class Superseded : Exception()
}
