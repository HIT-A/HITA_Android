package cn.limpu.hita.data.contacts

import org.json.JSONArray
import org.json.JSONObject

/** 解析随包内置的 iOS 同源通讯录 JSON；可选字段严格区分 JSON null 与缺省，避免把 "null" 字符串带进界面。 */
object CampusContactsParser {

    fun parse(jsonText: String, expectedCampus: ContactsCampus): CampusContactsDirectory {
        val root = JSONObject(jsonText)
        val campusKey = root.getString("campus")
        val parsedCampus = ContactsCampus.fromKey(campusKey)
            ?: throw IllegalArgumentException("Unknown contacts campus key: $campusKey")
        require(parsedCampus == expectedCampus) {
            "Expected $expectedCampus contacts, got $parsedCampus"
        }

        val departmentsJson = root.getJSONArray("departments")
        val departments = buildList<ContactDepartment> {
            for (i in 0 until departmentsJson.length()) {
                val deptObj = departmentsJson.getJSONObject(i)
                val entriesJson = deptObj.getJSONArray("entries")
                val entries = buildList<ContactEntry> {
                    for (j in 0 until entriesJson.length()) {
                        val entryObj = entriesJson.getJSONObject(j)
                        add(
                            ContactEntry(
                                id = entryObj.getString("id"),
                                unit = entryObj.getString("unit"),
                                person = entryObj.nullableString("person"),
                                role = entryObj.nullableString("role"),
                                duties = entryObj.optString("duties", ""),
                                phones = entryObj.stringList("phones"),
                                email = entryObj.nullableString("email"),
                                officeLocation = entryObj.nullableString("officeLocation"),
                                keywords = entryObj.stringList("keywords"),
                            ),
                        )
                    }
                }
                add(
                    ContactDepartment(
                        id = deptObj.getString("id"),
                        name = deptObj.getString("name"),
                        shortName = deptObj.getString("shortName"),
                        category = ContactCategory.fromRaw(deptObj.getString("category")),
                        summary = deptObj.optString("summary", ""),
                        officeLocation = deptObj.nullableString("officeLocation"),
                        mainPhone = deptObj.nullableString("mainPhone"),
                        email = deptObj.nullableString("email"),
                        sourceUrl = deptObj.nullableString("sourceURL"),
                        accessNote = deptObj.nullableString("accessNote"),
                        externalAction = if (deptObj.isNull("externalAction")) null else {
                            deptObj.getJSONObject("externalAction").let { action ->
                                ContactExternalLink(
                                    title = action.getString("title"),
                                    subtitle = action.nullableString("subtitle"),
                                    url = action.getString("url"),
                                )
                            }
                        },
                        keywords = deptObj.stringList("keywords"),
                        entries = entries,
                    ),
                )
            }
        }

        val hotlinesJson = root.getJSONArray("emergencyHotlines")
        val hotlines = buildList {
            for (i in 0 until hotlinesJson.length()) {
                val obj = hotlinesJson.getJSONObject(i)
                val options = if (obj.isNull("options")) {
                    null
                } else {
                    val arr = obj.getJSONArray("options")
                    buildList<ContactHotlineOption> {
                        for (j in 0 until arr.length()) {
                            val optionObj = arr.getJSONObject(j)
                            add(
                                ContactHotlineOption(
                                    id = optionObj.getString("id"),
                                    title = optionObj.getString("title"),
                                    subtitle = optionObj.nullableString("subtitle"),
                                    phone = optionObj.nullableString("phone"),
                                    externalUrl = optionObj.nullableString("externalURL"),
                                ),
                            )
                        }
                    }
                }
                add(
                    EmergencyHotline(
                        id = obj.getString("id"),
                        title = obj.getString("title"),
                        subtitle = obj.optString("subtitle", ""),
                        phone = obj.getString("phone"),
                        badge = obj.optString("badge", ""),
                        symbol = obj.optString("symbol", ""),
                        tint = ContactTint.fromRaw(obj.optString("tint", "indigo")),
                        officeLocation = obj.nullableString("officeLocation"),
                        sourceUrl = obj.nullableString("sourceURL"),
                        departmentId = obj.nullableString("departmentID"),
                        options = options,
                    ),
                )
            }
        }

        return CampusContactsDirectory(
            campus = parsedCampus,
            campusTitle = root.getString("campusTitle"),
            areaCode = root.getString("areaCode"),
            switchboard = root.getString("switchboard"),
            address = root.getString("address"),
            postalCode = root.getString("postalCode"),
            directoryUrl = root.getString("directoryURL"),
            updatedAt = root.getString("updatedAt"),
            quickScenarios = root.stringList("quickScenarios"),
            emergencyHotlines = hotlines,
            departments = departments,
        )
    }

    private fun JSONObject.nullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.stringList(key: String): List<String> {
        if (!has(key) || isNull(key)) return emptyList()
        val arr: JSONArray = optJSONArray(key) ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                if (arr.isNull(i)) continue
                arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
    }
}
