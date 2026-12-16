package cn.limpu.hita.ui.eas

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.switchMap
import androidx.lifecycle.viewModelScope
import cn.limpu.hita.data.repository.awaitEasDataState
import com.limpu.component.data.DataState
import com.limpu.component.data.Trigger
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.utils.LiveDataUtils
import kotlinx.coroutines.launch

abstract class EASViewModel(val easRepo: EASRepository) : ViewModel() {

    // 切窗时 UI 停止观察，验证和补全个人信息仍需连续执行。只在内存中暂存结果。
    private val webSession = MutableLiveData<DataState<Boolean>?>()
    internal val verifyingWebSession get() = webSession.value != null

    internal fun verifyWebSession(source: () -> LiveData<DataState<Boolean>>) {
        if (verifyingWebSession) return
        val request = source()
        webSession.value = DataState(DataState.STATE.LOADING)
        viewModelScope.launch {
            webSession.value = awaitEasDataState { request }
        }
    }

    internal fun observeWebSession(owner: LifecycleOwner, onResult: (DataState<Boolean>) -> Unit) {
        webSession.observe(owner) { state ->
            if (state == null || state.state == DataState.STATE.LOADING) return@observe
            webSession.value = null
            onResult(state)
        }
    }

    private val loginCheckController = MutableLiveData<Trigger>()
    val loginCheckResult:LiveData<DataState<Boolean>> = loginCheckController.switchMap{
        if(it.isActioning){
            return@switchMap easRepo.loginCheck()
        }
        return@switchMap LiveDataUtils.getMutableLiveData(DataState(DataState.STATE.NOTHING))
    }

    /**
     * 方法区
     */
    fun startLoginCheck(){
        loginCheckController.value = Trigger.actioning
    }

}