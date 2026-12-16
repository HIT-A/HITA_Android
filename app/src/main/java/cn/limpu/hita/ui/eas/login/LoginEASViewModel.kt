package cn.limpu.hita.ui.eas.login

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.switchMap
import com.limpu.component.data.DataState
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.eas.EASViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class LoginEASViewModel @Inject constructor(easRepo: EASRepository) : EASViewModel(easRepo) {

    /**
     * LiveData区
     */
    private val loginController:MutableLiveData<LoginTrigger> = MutableLiveData()
    // One switchMap per ViewModel. Recomposition must not resubmit the current credentials.
    val loginResultLiveData: LiveData<DataState<Boolean>> = loginController.switchMap {
        easRepo.login(it.username, it.password, it.campus)
    }

    /**
     * 方法区
     */

    fun startLogin(username:String,password:String, campus: EASToken.Campus){
        loginController.value = LoginTrigger.getActioning(username, password, campus, null)
    }

}