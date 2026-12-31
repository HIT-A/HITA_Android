package cn.limpu.hita.agent.tools

import cn.limpu.hita.agent.gateway.AgentSessionGuard
import cn.limpu.hita.agent.gateway.AndroidAgentContextProvider
import cn.limpu.hita.data.contacts.ContactCategory
import cn.limpu.hita.data.contacts.ContactsCampus
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

class SearchCampusContactsTool(
    private val contextFactory: (ReActToolInput) -> cn.limpu.hita.agent.gateway.AgentToolContext = {
        AndroidAgentContextProvider.fromInput(it)
    },
) : SuspendingReActTool {

    override suspend fun execute(input: ReActToolInput): String =
        run(contextFactory(input), input.actionInput)

    suspend fun run(context: cn.limpu.hita.agent.gateway.AgentToolContext, actionInput: String): String {
        val before = context.gateway.session()
        AgentToolAccess.authorize("search_campus_contacts", before.loggedIn, before.campus, actionInput)?.let {
            return it
        }
        // 显式二次校验：登录门禁绝不依赖目录表配置一项。
        if (!before.loggedIn) return AgentToolAccess.loginRequiredJson("校园通讯录")

        val obj = ReActToolArgs.parseObject(actionInput)
        val query = ReActToolArgs.optString(obj, "query", "keyword").ifBlank { null }
        val categoryRaw = ReActToolArgs.optString(obj, "category")
        val category = if (categoryRaw.isBlank()) {
            null
        } else {
            ContactCategory.entries.firstOrNull { cat ->
                cat.raw == categoryRaw ||
                    context.stringText(cat.titleRes) == categoryRaw ||
                    context.stringText(cat.shortTitleRes) == categoryRaw
            } ?: return AgentToolAccess.invalidParamJson(
                "category",
                "category 仅支持 " + ContactCategory.entries.joinToString("、") { it.raw },
            )
        }
        val limit = (ReActToolArgs.optInt(obj, "limit") ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val contactsCampus = ContactsCampus.fromEastCampus(before.campus)

        val result = context.contactsSearch(contactsCampus, query, category, limit)
        if (!AgentSessionGuard.sameAuthenticatedSession(before, context.gateway.session())) {
            return AgentToolAccess.sessionChangedJson()
        }

        val directory = result.directory
        val peopleArr = JSONArray()
        result.people.take(MAX_PEOPLE_SHOWN).forEach { match ->
            val personObj = JSONObject()
                .put("name", match.displayName)
                .put("department_name", match.department.name)
                .put("department_short_name", match.department.shortName)
                .put("unit", match.entry.unit)
                .put("duties", match.entry.duties)
                .put("phones", stringJsonArray(match.entry.phones))
            personObj
                .putTextIfPresent("role", match.entry.role)
                .putTextIfPresent("email", match.entry.email)
                .putTextIfPresent("office_location", match.entry.officeLocation)
            peopleArr.put(personObj)
        }

        val hotlinesArr = JSONArray()
        result.hotlines.forEach { hotline ->
            val hotlineObj = JSONObject()
                .put("title", hotline.title)
                .put("subtitle", hotline.subtitle)
                .put("phone", hotline.phone)
            hotlineObj.putTextIfPresent("office_location", hotline.officeLocation)
            if (!hotline.options.isNullOrEmpty()) {
                val optionsArr = JSONArray()
                hotline.options.take(MAX_OPTIONS_SHOWN).forEach { option ->
                    val optionObj = JSONObject().put("title", option.title)
                    optionObj
                        .putTextIfPresent("phone", option.phone)
                        .putTextIfPresent("subtitle", option.subtitle)
                        .putTextIfPresent("external_url", option.externalUrl)
                    optionsArr.put(optionObj)
                }
                hotlineObj.put("options", optionsArr)
            }
            hotlinesArr.put(hotlineObj)
        }

        val perDepartmentEntryCap = if (query == null) OVERVIEW_ENTRIES_PER_DEPT else SEARCH_ENTRIES_PER_DEPT
        val departmentsArr = JSONArray()
        result.matches.forEach { match ->
            val dept = match.department
            val entriesArr = JSONArray()
            match.matchedEntries.take(perDepartmentEntryCap).forEach { entry ->
                val entryObj = JSONObject()
                    .put("unit", entry.unit)
                    .put("duties", entry.duties)
                    .put("phones", stringJsonArray(entry.phones))
                entryObj
                    .putTextIfPresent("person", entry.person)
                    .putTextIfPresent("role", entry.role)
                    .putTextIfPresent("email", entry.email)
                    .putTextIfPresent("office_location", entry.officeLocation)
                entriesArr.put(entryObj)
            }
            val deptObj = JSONObject()
                .put("name", dept.name)
                .put("short_name", dept.shortName)
                .put("category", dept.category.raw)
                .put("category_title", context.stringText(dept.category.titleRes))
                .put("summary", dept.summary)
                .put("matched_entry_count", match.matchedEntries.size)
                .put("entries_returned", entriesArr.length())
                .put("entries", entriesArr)
            deptObj
                .putTextIfPresent("office_location", dept.officeLocation)
                .putTextIfPresent("main_phone", dept.mainPhone)
                .putTextIfPresent("email", dept.email)
                .putTextIfPresent("source_url", dept.sourceUrl)
                .putTextIfPresent("access_note", dept.accessNote)
            departmentsArr.put(deptObj)
        }

        val summaryText = buildString {
            append("在${AgentToolAccess.agentCampusTitle(before.campus)}通讯录（离线快照 ${directory.updatedAt}）中，")
            if (query != null) {
                append("关键词「$query」命中 ")
            } else {
                append("总览返回 ")
            }
            append("${peopleArr.length()} 位相关人员、${departmentsArr.length()} 个部门、${hotlinesArr.length()} 条常用热线；")
            append("校区总机 ${directory.switchboard}。")
        }

        return JSONObject()
            .put("ok", true)
            .put("campus", AgentToolAccess.agentCampusCode(before.campus))
            .put("campus_title", directory.campusTitle)
            .put("area_code", directory.areaCode)
            .put("switchboard", directory.switchboard)
            .put("address", directory.address)
            .put("postal_code", directory.postalCode)
            .put("directory_url", directory.directoryUrl)
            .put("data_updated_at", directory.updatedAt)
            .put("source_note", "应用内置离线通讯录快照，数据核验日期见 data_updated_at")
            .put("summary", summaryText)
            .put("matched_person_count", result.people.size)
            .put("matched_hotline_count", hotlinesArr.length())
            .put("matched_department_count", result.matches.size)
            .put("people", peopleArr)
            .put("hotlines", hotlinesArr)
            .put("departments", departmentsArr)
            .toString()
    }

    private companion object {
        const val DEFAULT_LIMIT = 6
        const val MAX_LIMIT = 20
        const val MAX_PEOPLE_SHOWN = 12
        const val MAX_OPTIONS_SHOWN = 12
        const val OVERVIEW_ENTRIES_PER_DEPT = 3
        const val SEARCH_ENTRIES_PER_DEPT = 6
    }
}
