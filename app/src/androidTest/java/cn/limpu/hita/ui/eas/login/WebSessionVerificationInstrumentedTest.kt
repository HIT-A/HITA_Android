package cn.limpu.hita.ui.eas.login

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.ui.eas.score.ScoreInquiryActivity
import com.limpu.component.data.DataState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebSessionVerificationInstrumentedTest {
    @Test
    fun sheetDeliversBackgroundSuccessOnceWhenReturningToForeground() {
        val pending = MutableLiveData<DataState<Boolean>>()
        var successes = 0
        ActivityScenario.launch(ScoreInquiryActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val sheet = PopUpLoginEAS()
                sheet.onResponseListener = object : PopUpLoginEAS.OnResponseListener {
                    override fun onSuccess(window: PopUpLoginEAS) { successes++ }
                    override fun onFailed(window: PopUpLoginEAS) = error("unexpected failure")
                    override fun onCancelled(window: PopUpLoginEAS) = error("unexpected cancellation")
                }
                sheet.showNow(activity.supportFragmentManager, "verify")
                ViewModelProvider(sheet)[LoginEASViewModel::class.java].verifyWebSession { pending }
            }
            scenario.moveToState(Lifecycle.State.CREATED)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertTrue(pending.hasActiveObservers())
                pending.value = DataState(DataState.STATE.LOADING)
                pending.value = DataState(true, DataState.STATE.SUCCESS)
                assertFalse(pending.hasObservers())
                assertEquals(0, successes)
            }
            repeat(2) {
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { assertEquals(1, successes) }
                scenario.moveToState(Lifecycle.State.CREATED)
            }
        }
    }
}
