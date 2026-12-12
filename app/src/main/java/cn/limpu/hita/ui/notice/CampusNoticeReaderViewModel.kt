package cn.limpu.hita.ui.notice

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.limpu.hita.data.repository.CampusNoticeArticleResult
import cn.limpu.hita.data.repository.CampusNoticeRepository
import cn.limpu.hita.data.source.web.notice.CampusNoticeLoginRequired
import cn.limpu.hita.data.source.web.notice.InfoPortalLoginPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class AttachmentState { IDLE, SAVING, SAVED, FAILED }

@HiltViewModel
internal class CampusNoticeReaderViewModel @Inject constructor(
    private val repository: CampusNoticeRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    var article by mutableStateOf<CampusNoticeArticleResult?>(null)
        private set
    var attachment by mutableStateOf(AttachmentState.IDLE)
        private set
    private var loading = false

    fun load(url: String, reload: Boolean = false) {
        if (loading || (!reload && article != null)) return
        loading = true
        article = null
        viewModelScope.launch {
            try {
                article = repository.readArticle(url)
            } finally {
                loading = false
            }
        }
    }

    fun clearResult() {
        if (attachment != AttachmentState.SAVING) attachment = AttachmentState.IDLE
    }

    fun save(pageUrl: String, link: String, destination: Uri) {
        if (attachment == AttachmentState.SAVING) return
        attachment = AttachmentState.SAVING
        viewModelScope.launch {
            try {
                if (destination.scheme != "content") throw IOException("Invalid document destination")
                repository.saveAttachment(pageUrl, link) {
                    context.contentResolver.openOutputStream(destination, "w")
                        ?: throw IOException("No output stream")
                }
                attachment = AttachmentState.SAVED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: CampusNoticeLoginRequired) {
                if (InfoPortalLoginPolicy.isPortalPage(pageUrl)) {
                    article = CampusNoticeArticleResult.LoginRequired
                    attachment = AttachmentState.IDLE
                } else attachment = AttachmentState.FAILED
            } catch (_: Exception) {
                // A SAF provider can revoke access or disappear while a file is being written.
                attachment = AttachmentState.FAILED
            }
        }
    }
}
