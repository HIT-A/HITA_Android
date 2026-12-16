package cn.limpu.hita.ui.resource

import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.data.model.resource.SearchSource
import cn.limpu.hita.data.model.resource.UnifiedResourceItem
import cn.limpu.hita.ui.design.HitaComposeTheme
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.limpu.hita.data.model.resource.ResourceSource
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.repository.ExternalResourceRepository
import cn.limpu.hita.data.repository.HoaRepository
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnifiedResourceSearchInstrumentedTest {
    @Test fun clearingQueryShowsOnlyHistoryAndLargeTextWarningsDoNotCoverCards() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val query = mutableStateOf("OS")
        val history = mutableStateOf(listOf("OS"))
        val course = UnifiedResourceItem.HoaCourse("os", "课程资料测试条目", "OS", "course", emptyList())
        val snapshot = ResourceSearchSnapshot(
            ResourceSearchKey("OS", null),
            mapOf(SearchSource.HOA to ResourceSearchSourceState(items = listOf(course)).fail()),
        )
        fun bounds(text: String): Rect? {
            fun find(node: AccessibilityNodeInfo?): Rect? {
                if (node == null) return null
                if (node.isVisibleToUser && node.text?.toString()?.contains(text) == true) {
                    return Rect().also { node.getBoundsInScreen(it) }
                }
                for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
                return null
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            return find(instrumentation.uiAutomation.rootInActiveWindow)
        }
        fun awaitBounds(text: String): Rect {
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < deadline) {
                instrumentation.waitForIdleSync()
                bounds(text)?.let { return it }
                SystemClock.sleep(40)
            }
            error("Missing text: $text")
        }

        ActivityScenario.launch<UnifiedResourceSearchActivity>(
            Intent(app, UnifiedResourceSearchActivity::class.java),
        ).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                        HitaComposeTheme {
                            // 单独挂载列表时没有正式页面的标题栏和搜索框，首行要避开系统栏。
                            Box(Modifier.safeDrawingPadding().width(320.dp)) {
                                ResourceSearchList(
                                    query.value, snapshot, history.value,
                                    onClearHistory = { history.value = emptyList() },
                                    onSelectHistory = {},
                                    onRetry = {},
                                    onOpen = {},
                                )
                            }
                        }
                    }
                }
            }
            val stale = awaitBounds(app.getString(R.string.resource_stale_notice))
            val warning = awaitBounds(app.getString(R.string.resource_source_failed, app.getString(SearchSource.HOA.displayTagRes)))
            val retry = awaitBounds(app.getString(R.string.resource_retry))
            val card = awaitBounds(course.displayName)
            assertTrue(stale.bottom <= warning.top)
            assertTrue(warning.bottom <= card.top && retry.bottom <= card.top)
            assertNull(bounds(app.getString(R.string.resource_history)))

            // Reproduce a late failure after the user has already cleared the field.
            scenario.onActivity { query.value = "" }
            val header = awaitBounds(app.getString(R.string.resource_history))
            val clear = awaitBounds(app.getString(R.string.resource_clear_history))
            val term = awaitBounds("OS")
            assertTrue(header.bottom <= term.top && clear.bottom <= term.top)
            assertNull(bounds(app.getString(R.string.resource_retry)))
            assertNull(bounds(app.getString(R.string.resource_stale_notice)))
            assertNull(bounds(course.displayName))

            assertTrue(device.click(clear.centerX(), clear.centerY()))
            assertTrue(device.wait(Until.gone(By.text(app.getString(R.string.resource_history))), 8_000))
            assertTrue("清空按钮没有触发回调", history.value.isEmpty())
            assertNull(bounds("OS"))
        }
    }

    @Test fun savedNestedDirectoryTakesPrecedenceOverTheLaunchIntent() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val eas = EntryPointAccessors.fromApplication(app, EasRepositoryWiringEntryPoint::class.java).easRepository()
        val saved = SavedStateHandle()
        val source = ResourceSource.FIREWORKS // Directory entries are local links; no remote request.

        withContext(Dispatchers.Main) {
            val original = UnifiedResourceSearchViewModel(HoaRepository(), ExternalResourceRepository(), eas, saved)
            original.browse("fixture-root", source)
            original.browse("fixture-root/fixture-child", source)

            val restored = UnifiedResourceSearchViewModel(HoaRepository(), ExternalResourceRepository(), eas, saved)
            restored.restore("", ResourceFolder(ResourceFolderKey(source, "old-launch-target"), "old"))
            val nested = withTimeout(5_000) {
                restored.state.first { it.directory?.loading == false }
            }
            assertEquals(listOf("fixture-root", "fixture-root/fixture-child"), nested.stack.map { it.key.path })
            assertEquals("fixture-root/fixture-child", nested.directory?.key?.path)
            assertEquals(source, nested.directory?.entries?.single()?.source)

            restored.back()
            val parent = withTimeout(5_000) {
                restored.state.first { it.directory?.loading == false && it.directory.key.path == "fixture-root" }
            }
            assertEquals(listOf("fixture-root"), parent.stack.map { it.key.path })
            assertFalse(restored.back())
            restored.exitBrowse()
            assertNull(restored.state.value.directory)
        }
    }
}
