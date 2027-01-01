package cn.limpu.hita.data.contacts

import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken

/** 内置通讯录校区标识；资产文件名与 iOS `Resources/CampusContacts` 保持一致。 */
enum class ContactsCampus(val key: String, val assetFileName: String) {
    SHENZHEN("shenzhen", "shenzhen-contacts.json"),
    HARBIN("harbin", "harbin-contacts.json"),
    WEIHAI("weihai", "weihai-contacts.json"),
    ;

    val assetPath: String get() = "campus_contacts/$assetFileName"

    companion object {
        fun fromEastCampus(campus: EASToken.Campus): ContactsCampus = when (campus) {
            EASToken.Campus.SHENZHEN -> SHENZHEN
            EASToken.Campus.BENBU -> HARBIN
            EASToken.Campus.WEIHAI -> WEIHAI
        }

        fun fromKey(key: String): ContactsCampus? = entries.firstOrNull { it.key == key }
    }
}

enum class ContactTint(val raw: String) {
    RED("red"),
    BLUE("blue"),
    ORANGE("orange"),
    TEAL("teal"),
    GREEN("green"),
    INDIGO("indigo"),
    PURPLE("purple"),
    ;

    companion object {
        fun fromRaw(raw: String): ContactTint = entries.firstOrNull { it.raw == raw } ?: INDIGO
    }
}

enum class ContactCategory(
    val raw: String,
    val titleRes: Int,
    val shortTitleRes: Int,
    val tint: ContactTint,
) {
    ACADEMIC("academic", R.string.contact_cat_academic, R.string.contact_cat_academic_short, ContactTint.INDIGO),
    STUDENT_AFFAIRS(
        "studentAffairs",
        R.string.contact_cat_student_affairs,
        R.string.contact_cat_student_affairs_short,
        ContactTint.TEAL,
    ),
    LOGISTICS_SECURITY(
        "logisticsSecurity",
        R.string.contact_cat_logistics_security,
        R.string.contact_cat_logistics_security_short,
        ContactTint.ORANGE,
    ),
    FINANCE_ASSETS(
        "financeAssets",
        R.string.contact_cat_finance_assets,
        R.string.contact_cat_finance_assets_short,
        ContactTint.GREEN,
    ),
    IT_LIBRARY("itLibrary", R.string.contact_cat_it_library, R.string.contact_cat_it_library_short, ContactTint.BLUE),
    ADMINISTRATION(
        "administration",
        R.string.contact_cat_administration,
        R.string.contact_cat_administration_short,
        ContactTint.PURPLE,
    ),
    FACULTIES("faculties", R.string.contact_cat_faculties, R.string.contact_cat_faculties_short, ContactTint.INDIGO),
    ;

    companion object {
        fun fromRaw(raw: String): ContactCategory =
            entries.firstOrNull { it.raw == raw } ?: throw IllegalArgumentException("Unknown contact category: $raw")
    }
}

data class ContactExternalLink(
    val title: String,
    val subtitle: String?,
    val url: String,
)

data class ContactHotlineOption(
    val id: String,
    val title: String,
    val subtitle: String?,
    val phone: String?,
    val externalUrl: String?,
)

data class EmergencyHotline(
    val id: String,
    val title: String,
    val subtitle: String,
    val phone: String,
    val badge: String,
    val symbol: String,
    val tint: ContactTint,
    val officeLocation: String?,
    val sourceUrl: String?,
    val departmentId: String?,
    val options: List<ContactHotlineOption>?,
)

data class ContactEntry(
    val id: String,
    val unit: String,
    val person: String?,
    val role: String?,
    val duties: String,
    val phones: List<String>,
    val email: String?,
    val officeLocation: String?,
    val keywords: List<String>,
) {
    val hasPersonName: Boolean get() = !person.isNullOrBlank()

    val primaryPhone: String? get() = phones.firstOrNull()

    val displayHeadline: String
        get() {
            val name = person?.trim()
            return if (!name.isNullOrEmpty()) "$unit · $name" else unit
        }
}

data class ContactDepartment(
    val id: String,
    val name: String,
    val shortName: String,
    val category: ContactCategory,
    val summary: String,
    val officeLocation: String?,
    val mainPhone: String?,
    val email: String?,
    val sourceUrl: String?,
    val accessNote: String?,
    val externalAction: ContactExternalLink?,
    val keywords: List<String>,
    val entries: List<ContactEntry>,
) {
    val primaryPhone: String?
        get() = mainPhone?.takeIf { it.isNotBlank() } ?: entries.firstNotNullOfOrNull { it.primaryPhone }
}

data class CampusContactsDirectory(
    val campus: ContactsCampus,
    val campusTitle: String,
    val areaCode: String,
    val switchboard: String,
    val address: String,
    val postalCode: String,
    val directoryUrl: String,
    val updatedAt: String,
    val quickScenarios: List<String>,
    val emergencyHotlines: List<EmergencyHotline>,
    val departments: List<ContactDepartment>,
) {
    val totalEntryCount: Int get() = departments.sumOf { it.entries.size }

    val namedPersonCount: Int get() = departments.sumOf { dept -> dept.entries.count { it.hasPersonName } }

    fun findDepartment(id: String?): ContactDepartment? = id?.let { target ->
        departments.firstOrNull { it.id == target }
    }
}

data class ContactPersonMatch(
    val department: ContactDepartment,
    val entry: ContactEntry,
    val score: Int,
) {
    val id: String get() = "${department.id}:${entry.id}"

    val displayName: String
        get() = entry.person?.trim()?.takeIf { it.isNotEmpty() } ?: entry.unit
}

data class ContactDepartmentMatch(
    val department: ContactDepartment,
    val matchedEntries: List<ContactEntry>,
    val score: Int,
) {
    val id: String get() = department.id
}

data class ContactsSearchResult(
    val directory: CampusContactsDirectory,
    val people: List<ContactPersonMatch>,
    val hotlines: List<EmergencyHotline>,
    val matches: List<ContactDepartmentMatch>,
) {
    val isEmpty: Boolean get() = people.isEmpty() && matches.isEmpty() && hotlines.isEmpty()
}

fun cleanPhoneForDial(rawPhone: String): String = rawPhone.filter { it.isDigit() || it == '+' }

fun telUriForPhone(rawPhone: String): String? =
    cleanPhoneForDial(rawPhone).takeIf { it.isNotEmpty() }?.let { "tel:$it" }

fun mailtoUriForEmail(rawEmail: String): String? {
    val trimmed = rawEmail.trim()
    return if (trimmed.isNotEmpty() && '@' in trimmed) "mailto:$trimmed" else null
}
