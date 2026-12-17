package cn.limpu.hita.data.source.web.eas

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import com.limpu.component.data.DataState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 仅在真机显式指定本测试与 hitaReadOnlyShenzhen=true 时运行。只读当前学期，
 * 不提交导入、不写登录态、不使用已存密码。常规 CI 不连接真实教务。
 */
@RunWith(AndroidJUnit4::class)
class ShenzhenReadOnlyDeviceTest {
    @Test fun previewCurrentTerm() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("hitaReadOnlyShenzhen") == "true" &&
            args.getString("class") == javaClass.name + "#previewCurrentTerm")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "cn.limpu.hita.diag")
        val token = EasPreferenceSource(context).getEasToken()
        check(token.campus == EASToken.Campus.SHENZHEN && token.isLogin())
        token.allowShenzhenApiRelogin = false
        val source = EASWebSource()
        Log.i(TAG, "session api=${!token.accessToken.isNullOrBlank()} web=${token.hasShenzhenWebSession()}")
        runBlocking {
            val terms = source.getAllTermsOnce(token)
            val current = terms.data.orEmpty().filter { it.isCurrent }
            Log.i(TAG, "terms state=${terms.state} rows=${terms.data?.size} current=${current.size}")
            check(terms.state == DataState.STATE.SUCCESS)
            val term = current.singleOrNull() ?: error("Missing unique current term")
            val date = source.getStartDateOnce(token, term)
            Log.i(TAG, "start state=${date.state} available=${date.data != null}")
            val schedule = source.getScheduleStructureOnce(term, token.stutype == EASToken.TYPE.UNDERGRAD, token)
            Log.i(TAG, "schedule state=${schedule.state} rows=${schedule.data?.size}")
            assertTrue(date.data != null && !schedule.data.isNullOrEmpty())
            val courses = source.getTimetableOfTermOnce(term, token)
            val unscheduled = Regex("""有 (\d+) 条记录未排时间""").find(courses.message.orEmpty())
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            Log.i(TAG, "preview state=${courses.state} rows=${courses.data?.size} unscheduled=$unscheduled")
            assertTrue(courses.state == DataState.STATE.SUCCESS && !courses.data.isNullOrEmpty())
        }
    }

    private companion object {
        const val TAG = "HitaReadOnly"
    }
}
