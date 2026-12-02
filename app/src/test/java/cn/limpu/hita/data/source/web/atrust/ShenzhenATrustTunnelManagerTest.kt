package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import cn.limpu.hita.BuildConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ShenzhenATrustTunnelManagerTest {

    private val payload = ShenzhenATrustPayload(
        unityData = """{"ticket":"t-1"}""",
        netscapeCookies = "sid=1",
    )

    @Test
    fun `initial state is disabled before the user enables the tunnel`() {
        val manager = manager(prefs = FakePreferences(enabled = false))
        assertEquals(ShenzhenATrustState.DISABLED, manager.currentState())
        assertFalse(manager.isEnabled)
        assertFalse(manager.isConnected)
    }

    @Test
    fun `ensure connected never touches the sdk while the tunnel is disabled`() = runBlocking {
        val sdk = FakeShenzhenATrustSdk()
        val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = false))
        assertFalse(manager.ensureConnected())
        assertEquals(0, sdk.startAutoTicketCalls)
        assertEquals(0, sdk.startCasAuthCalls)
    }

    @Test
    fun `connect refuses when the sdk implementation is unavailable`() = runBlocking {
        val sdk = FakeShenzhenATrustSdk().apply { isAvailable = false }
        val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))
        assertFalse(manager.connect(payload))
        assertEquals(0, sdk.startCasAuthCalls)
    }

    @Test
    fun `enabling the tunnel keeps it disconnected until authenticated`() {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk()
        val prefs = FakePreferences(enabled = false)
        val manager = manager(sdk = sdk, prefs = prefs)

        manager.setEnabled(true)

        assertTrue(prefs.enabled)
        assertEquals(ShenzhenATrustState.DISCONNECTED, manager.currentState())
        assertFalse(manager.isConnected)
    }

    @Test
    fun `ensure connected accepts an already authenticated sdk without auto ticket`() = runBlocking {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk().apply { authOk = false }
        val prefs = FakePreferences(enabled = true)
        val manager = manager(sdk = sdk, prefs = prefs)

        sdk.authOk = true
        assertTrue(manager.ensureConnected())
        assertEquals(ShenzhenATrustState.CONNECTED, manager.currentState())
        assertEquals(0, sdk.startAutoTicketCalls)
        assertTrue(prefs.lastConnectedAt > 0L)
    }

    @Test
    fun `ensure connected only starts auto ticket once while the session stays armed`() = runBlocking {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk().apply { autoTicketResult = true }
        val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))

        assertTrue(manager.ensureConnected())
        assertEquals(ShenzhenATrustState.CONNECTED, manager.currentState())
        assertEquals(1, sdk.startAutoTicketCalls)

        assertTrue(manager.ensureConnected())
        assertEquals(1, sdk.startAutoTicketCalls)
    }

    @Test
    fun `ensure connected falls back to disconnected when auto ticket is rejected`() = runBlocking {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk().apply { autoTicketResult = false }
        val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))

        assertFalse(manager.ensureConnected())
        assertEquals(ShenzhenATrustState.DISCONNECTED, manager.currentState())
        assertEquals(1, sdk.startAutoTicketCalls)
    }

    @Test
    fun `connect forwards the cas payload and persists the enabled flag`() = runBlocking {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk().apply {
            onStartCasAuth = { emitAuthSuccess() }
        }
        val prefs = FakePreferences(enabled = false)
        val manager = manager(sdk = sdk, prefs = prefs)

        assertTrue(manager.connect(payload))

        assertEquals(ShenzhenATrustState.CONNECTED, manager.currentState())
        assertTrue(prefs.enabled)
        assertTrue(prefs.lastConnectedAt > 0L)
        assertEquals(1, sdk.startCasAuthCalls)
        assertEquals(ShenzhenATrustTunnelManager.CAS_SERVER_URL, sdk.lastServerUrl)
        assertEquals(payload.netscapeCookies, sdk.lastCookies)
        assertEquals(payload.unityData, sdk.lastUnityData)
    }

    @Test
    fun `connect failure is reported as failed instead of throwing`() = runBlocking {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk().apply {
            onStartCasAuth = { emitAuthFailure(1301, "expired ticket") }
        }
        val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))

        assertFalse(manager.connect(payload))
        assertEquals(ShenzhenATrustState.FAILED, manager.currentState())
    }

    @Test
    fun `connect timeout cancels the sdk attempt and returns false`() = runBlocking {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk()
        val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))

        assertFalse(manager.connect(payload, timeoutMs = 50))

        assertEquals(1, sdk.cancelAuthCalls)
        assertEquals(ShenzhenATrustState.FAILED, manager.currentState())
    }

    @Test
    fun `disconnect logs the sdk session out and clears the user preference`() = runBlocking {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk().apply {
            onStartCasAuth = { emitAuthSuccess() }
        }
        val prefs = FakePreferences(enabled = true)
        val manager = manager(sdk = sdk, prefs = prefs)
        assertTrue(manager.connect(payload))

        manager.disconnect()

        assertEquals(ShenzhenATrustState.DISABLED, manager.currentState())
        assertEquals(1, sdk.logoutCalls)
        assertEquals(1, sdk.cancelAuthCalls)
        assertFalse(prefs.enabled)
    }

    @Test
    fun `turning the tunnel off clears the session and reports disabled`() {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk()
        val prefs = FakePreferences(enabled = true)
        val manager = manager(sdk = sdk, prefs = prefs)

        manager.setEnabled(false)

        assertFalse(prefs.enabled)
        assertEquals(ShenzhenATrustState.DISABLED, manager.currentState())
        assertEquals(1, sdk.logoutCalls)
        assertEquals(1, sdk.cancelAuthCalls)
    }

    @Test
    fun `logout callbacks map server rejection to failed and user logout to disconnected`() =
        runBlocking {
            assumeSdkEnabled()
            val sdk = FakeShenzhenATrustSdk().apply {
                onStartCasAuth = { emitAuthSuccess() }
            }
            val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))
            assertTrue(manager.connect(payload))

            sdk.emitLogout(code = 1, userInitiated = false)
            assertEquals(ShenzhenATrustState.FAILED, manager.currentState())

            sdk.emitLogout(code = 0, userInitiated = true)
            assertEquals(ShenzhenATrustState.DISCONNECTED, manager.currentState())
        }

    @Test
    fun `foreground reconciles a dropped session with a single auto ticket attempt`() =
        runBlocking {
            assumeSdkEnabled()
            val sdk = FakeShenzhenATrustSdk().apply {
                onStartCasAuth = { emitAuthSuccess() }
            }
            val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))
            assertTrue(manager.connect(payload))

            sdk.authOk = false
            sdk.autoTicketResult = true
            manager.onForeground()
            assertEquals(ShenzhenATrustState.CONNECTED, manager.currentState())
            assertEquals(1, sdk.startAutoTicketCalls)

            sdk.autoTicketResult = false
            manager.onForeground()
            assertEquals(ShenzhenATrustState.DISCONNECTED, manager.currentState())
        }

    @Test
    fun `sdk version is exposed without crashing when available`() {
        assumeSdkEnabled()
        val sdk = FakeShenzhenATrustSdk().apply { sdkVersion = "2.7.10.2-fake" }
        val manager = manager(sdk = sdk, prefs = FakePreferences(enabled = true))
        assertEquals("2.7.10.2-fake", manager.currentSdkVersion())
        assertNotEquals("", manager.currentSdkVersion())
    }

    private fun manager(
        sdk: FakeShenzhenATrustSdk = FakeShenzhenATrustSdk(),
        prefs: FakePreferences = FakePreferences(),
    ): ShenzhenATrustTunnelManager = ShenzhenATrustTunnelManager(
        applicationContext = null,
        sdk = sdk,
        preferences = prefs,
    )

    private fun assumeSdkEnabled() {
        assumeTrue(
            "Requires a build that bundles SangforSDK.aar " +
                "(BuildConfig.ATRUST_SDK_ENABLED == true)",
            BuildConfig.ATRUST_SDK_ENABLED,
        )
    }

    private class FakePreferences(
        override var enabled: Boolean = false,
        override var lastConnectedAt: Long = 0L,
    ) : ShenzhenATrustPreferences

    private class FakeShenzhenATrustSdk : ShenzhenATrustSdk {
        override var isAvailable: Boolean = true
        override var sdkVersion: String = "fake-sdk"

        var initializeResult: Boolean = true
        var initializeCalls: Int = 0
        var autoTicketResult: Boolean = false
        var startAutoTicketCalls: Int = 0
        var authOk: Boolean = false
        var startCasAuthCalls: Int = 0
        var lastServerUrl: String? = null
        var lastCookies: String? = null
        var lastUnityData: String? = null
        var cancelAuthCalls: Int = 0
        var logoutCalls: Int = 0
        var onStartCasAuth: (() -> Unit)? = null

        private var authCallback: ShenzhenATrustSdk.AuthCallback? = null
        private var logoutCallback: ((code: Int, message: String?) -> Unit)? = null

        override fun initialize(context: Context): Boolean {
            initializeCalls += 1
            return initializeResult
        }

        override fun setAuthCallback(callback: ShenzhenATrustSdk.AuthCallback) {
            authCallback = callback
        }

        override fun setLogoutCallback(callback: (code: Int, message: String?) -> Unit) {
            logoutCallback = callback
        }

        override fun startAutoTicket(): Boolean {
            startAutoTicketCalls += 1
            return autoTicketResult
        }

        override fun isAuthOk(): Boolean = authOk

        override fun startCasAuth(serverUrl: String, cookies: String, unityData: String) {
            startCasAuthCalls += 1
            lastServerUrl = serverUrl
            lastCookies = cookies
            lastUnityData = unityData
            onStartCasAuth?.invoke()
        }

        override fun cancelAuth() {
            cancelAuthCalls += 1
        }

        override fun logout() {
            logoutCalls += 1
        }

        fun emitAuthSuccess() {
            authCallback?.onSuccess()
        }

        fun emitAuthFailure(code: Int, message: String?) {
            authCallback?.onFailure(code, message)
        }

        fun emitLogout(code: Int, userInitiated: Boolean) {
            logoutCallback?.invoke(if (userInitiated) 0 else code, null)
        }
    }
}
