package cn.limpu.hita.agent.gateway

import android.app.Application
import cn.limpu.hita.data.contacts.CampusContactsRepository
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.agent.tools.ReActToolInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 为 ReAct 工具提供默认的 Android 上下文。只缓存与账号无关的通讯录索引仓库，网关每次按当前仓储实例构造。 */
object AndroidAgentContextProvider {

    @Volatile private var contactsRepo: CampusContactsRepository? = null

    private fun contactsRepository(app: Application): CampusContactsRepository {
        contactsRepo?.let { return it }
        return synchronized(this) {
            contactsRepo ?: CampusContactsRepository(app).also { contactsRepo = it }
        }
    }

    fun fromInput(input: ReActToolInput): AgentToolContext =
        forDependencies(input.application, input.easRepository)

    fun forDependencies(application: Application, easRepository: EASRepository): AgentToolContext {
        val app = application
        val repo = contactsRepository(app)
        return AgentToolContext(
            gateway = AndroidAgentReadGateway(app, easRepository),
            contactsSearch = { campus, query, category, limit ->
                withContext(Dispatchers.Default) {
                    repo.search(campus, query, category, limit)
                }
            },
            stringText = { resId -> app.getString(resId) },
        )
    }
}
