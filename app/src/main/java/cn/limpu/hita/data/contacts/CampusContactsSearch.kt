package cn.limpu.hita.data.contacts

import java.text.Normalizer
import java.util.Locale

data class ContactCharPinyin(
    val char: Char,
    val syllables: List<String>,
)

data class IndexedContactName(
    val chars: List<ContactCharPinyin>,
)

/** 针对单个校区目录预建的人名/部门拼音索引，避免每次搜索重复计算音节。 */
data class ContactsSearchIndex(
    val campus: ContactsCampus,
    val updatedAt: String,
    val totalEntryCount: Int,
    val firstDepartmentId: String?,
    val personIndexByEntryId: Map<String, IndexedContactName>,
    val departmentIndexByDeptId: Map<String, IndexedContactName>,
) {
    fun matches(directory: CampusContactsDirectory): Boolean =
        campus == directory.campus &&
            updatedAt == directory.updatedAt &&
            totalEntryCount == directory.totalEntryCount &&
            firstDepartmentId == directory.departments.firstOrNull()?.id

    companion object {
        fun build(directory: CampusContactsDirectory): ContactsSearchIndex {
            val personMap = HashMap<String, IndexedContactName>()
            val deptMap = HashMap<String, IndexedContactName>()
            for (dept in directory.departments) {
                deptMap[dept.id] = CampusContactsSearch.buildIndexedName(dept.shortName, isPersonName = false)
                for (entry in dept.entries) {
                    val person = entry.person?.trim()
                    if (!person.isNullOrEmpty()) {
                        personMap[entry.id] = CampusContactsSearch.buildIndexedName(person, isPersonName = true)
                    }
                }
            }
            return ContactsSearchIndex(
                campus = directory.campus,
                updatedAt = directory.updatedAt,
                totalEntryCount = directory.totalEntryCount,
                firstDepartmentId = directory.departments.firstOrNull()?.id,
                personIndexByEntryId = personMap,
                departmentIndexByDeptId = deptMap,
            )
        }
    }
}

/**
 * 通讯录离线搜索：支持中文姓名、姓+称谓/职务（李老师、朱处长）、全拼、首字母、
 * 汉拼混写（李zy、l钊颖）、多音姓氏（单 shan/dan、曾 zeng/ceng）、办事场景词、
 * 部门/学院名、办公房间号、邮箱与电话号码。打分与分支顺序对齐 iOS CampusContactsRepository。
 */
object CampusContactsSearch {

    private const val MAX_DFS_NODES = 120_000
    private const val MAX_NAME_QUERY_CHARS = 32

    private val polyphoneSurnameOverrides: Map<Char, List<String>> = mapOf(
        '曾' to listOf("zeng", "ceng"),
        '单' to listOf("shan", "dan"),
        '区' to listOf("ou", "qu"),
        '解' to listOf("xie", "jie"),
        '查' to listOf("zha", "cha"),
        '仇' to listOf("qiu", "chou"),
        '翟' to listOf("zhai", "di"),
        '乐' to listOf("yue", "le"),
        '牟' to listOf("mu", "mou"),
        '盖' to listOf("ge", "gai"),
        '朴' to listOf("piao", "pu"),
        '任' to listOf("ren"),
        '缪' to listOf("miao", "miu"),
        '种' to listOf("chong", "zhong"),
        '折' to listOf("she", "zhe"),
        '柏' to listOf("bai", "bo"),
        '宁' to listOf("ning"),
        '覃' to listOf("qin", "tan"),
        '沈' to listOf("shen"),
        '华' to listOf("hua"),
        '员' to listOf("yun", "yuan"),
        '瞿' to listOf("qu"),
        '曲' to listOf("qu"),
        '纪' to listOf("ji"),
        '殷' to listOf("yin"),
        '尉' to listOf("yu", "wei"),
        '逄' to listOf("pang"),
        '长' to listOf("chang", "zhang"),
        '朝' to listOf("chao", "zhao"),
        '重' to listOf("chong", "zhong"),
        '盛' to listOf("sheng", "cheng"),
    )

    private val polyphoneGivenCharOverrides: Map<Char, List<String>> = mapOf(
        '茜' to listOf("qian", "xi"),
        '娜' to listOf("na", "nuo"),
        '乐' to listOf("le", "yue"),
        '朝' to listOf("chao", "zhao"),
        '长' to listOf("chang", "zhang"),
        '盛' to listOf("sheng", "cheng"),
        '蔚' to listOf("wei", "yu"),
        '露' to listOf("lu", "lou"),
        '宁' to listOf("ning"),
        '行' to listOf("xing", "hang"),
        '重' to listOf("zhong", "chong"),
        '泽' to listOf("ze"),
        '单' to listOf("dan", "shan"),
    )

    private val honorificSuffixes: List<Pair<String, Boolean>> = listOf(
        "常务副院长" to true, "常务副部长" to true, "常务副主任" to true,
        "副处长" to true, "副主任" to true, "副部长" to true, "副书记" to true,
        "副院长" to true, "副馆长" to true, "副科长" to true, "副所长" to true,
        "总务长" to true, "辅导员" to true, "班主任" to true,
        "研究生秘书" to true, "教学秘书" to true,
        "处长" to true, "主任" to true, "部长" to true, "书记" to true,
        "院长" to true, "馆长" to true, "科长" to true, "所长" to true, "秘书" to true,
        "老师" to false, "教授" to false, "博士" to false,
    )

    private data class HonorificQuery(
        val nameCore: String,
        val title: String,
        val isSpecificRole: Boolean,
    )

    fun personSections(
        directory: CampusContactsDirectory,
        category: ContactCategory? = null,
    ): List<Pair<ContactDepartment, List<ContactPersonMatch>>> {
        val scoped = if (category != null) {
            directory.departments.filter { it.category == category }
        } else {
            directory.departments
        }
        return scoped.mapNotNull { department ->
            val people = department.entries
                .filter { it.hasPersonName }
                .map { ContactPersonMatch(department = department, entry = it, score = 1) }
            if (people.isEmpty()) null else department to people
        }
    }

    fun search(
        directory: CampusContactsDirectory,
        index: ContactsSearchIndex,
        query: String? = null,
        category: ContactCategory? = null,
        limit: Int? = null,
    ): ContactsSearchResult {
        val trimmedQuery = query?.trim().orEmpty()
        val scopedDepartments = if (category != null) {
            directory.departments.filter { it.category == category }
        } else {
            directory.departments
        }

        if (trimmedQuery.isEmpty()) {
            val allMatches = scopedDepartments.map { dept ->
                ContactDepartmentMatch(department = dept, matchedEntries = dept.entries, score = 1)
            }
            val limited = if (limit != null) allMatches.take(limit) else allMatches
            return ContactsSearchResult(
                directory = directory,
                people = emptyList(),
                hotlines = if (category == null) directory.emergencyHotlines else emptyList(),
                matches = limited,
            )
        }

        val safeIndex = if (index.matches(directory)) index else ContactsSearchIndex.build(directory)
        val tokens = tokenize(trimmedQuery)
        val normalizedFull = normalize(trimmedQuery)
        val compactNameQuery = compactNameToken(normalizedFull)
        val isSingleAsciiLetter = tokens.size == 1 && isSingleAsciiLetterToken(tokens[0])

        val matchedHotlines = if (category == null && !isSingleAsciiLetter) {
            directory.emergencyHotlines.filter { hotline ->
                val optionTexts = (hotline.options.orEmpty()).flatMap { option ->
                    listOf(
                        option.title,
                        option.subtitle.orEmpty(),
                        option.phone.orEmpty(),
                        option.externalUrl.orEmpty(),
                    )
                }
                val haystack = normalize(
                    (
                        listOf(hotline.title, hotline.subtitle, hotline.phone, hotline.badge, hotline.officeLocation.orEmpty()) +
                            optionTexts
                        ).joinToString(" "),
                )
                val digitHaystack = digitsOnly(
                    (listOf(hotline.phone) + hotline.options.orEmpty().mapNotNull { it.phone }).joinToString(" "),
                )
                matchesAllTokens(tokens, haystack, digitHaystack)
            }
        } else {
            emptyList()
        }

        val scoredPeople = ArrayList<ContactPersonMatch>()
        val scoredMatches = ArrayList<ContactDepartmentMatch>()

        for (department in scopedDepartments) {
            val deptIndexed = safeIndex.departmentIndexByDeptId[department.id]
            val deptScore = scoreDepartmentHeader(
                department = department,
                departmentIndex = deptIndexed,
                normalizedFull = normalizedFull,
                compactNameQuery = compactNameQuery,
                tokens = tokens,
                isSingleAsciiLetter = isSingleAsciiLetter,
            )

            val scoredEntries = ArrayList<Pair<ContactEntry, Int>>()
            for (entry in department.entries) {
                val personIndexed = safeIndex.personIndexByEntryId[entry.id]
                val entryScore = scoreEntry(
                    entry = entry,
                    department = department,
                    personIndex = personIndexed,
                    departmentIndex = deptIndexed,
                    normalizedFull = normalizedFull,
                    compactNameQuery = compactNameQuery,
                    tokens = tokens,
                )
                if (entryScore > 0) {
                    scoredEntries.add(entry to entryScore)
                    if (entry.hasPersonName) {
                        scoredPeople.add(ContactPersonMatch(department, entry, entryScore))
                    }
                }
            }

            scoredEntries.sortWith { a, b ->
                val byScore = b.second.compareTo(a.second)
                if (byScore != 0) byScore else a.first.id.compareTo(b.first.id)
            }

            if (scoredEntries.isNotEmpty()) {
                val bestEntryScore = scoredEntries[0].second
                scoredMatches.add(
                    ContactDepartmentMatch(
                        department = department,
                        matchedEntries = scoredEntries.map { it.first },
                        score = bestEntryScore * 2 + deptScore,
                    ),
                )
            } else if (deptScore > 0) {
                scoredMatches.add(
                    ContactDepartmentMatch(
                        department = department,
                        matchedEntries = department.entries,
                        score = deptScore,
                    ),
                )
            }
        }

        scoredPeople.sortWith { a, b ->
            val byScore = b.score.compareTo(a.score)
            if (byScore != 0) {
                byScore
            } else {
                val byName = a.displayName.compareTo(b.displayName)
                if (byName != 0) byName else a.id.compareTo(b.id)
            }
        }

        scoredMatches.sortWith { a, b ->
            val byScore = b.score.compareTo(a.score)
            if (byScore != 0) byScore else a.department.id.compareTo(b.department.id)
        }

        return ContactsSearchResult(
            directory = directory,
            people = scoredPeople,
            hotlines = matchedHotlines,
            matches = if (limit != null) scoredMatches.take(limit) else scoredMatches,
        )
    }

    internal fun buildIndexedName(rawText: String, isPersonName: Boolean): IndexedContactName {
        val normalized = normalize(rawText)
        val chars = ArrayList<ContactCharPinyin>()
        normalized.forEachIndexed { idx, ch ->
            if (ch.isWhitespace() || isPunctuation(ch)) return@forEachIndexed
            val syllables = if (isAsciiAlpha(ch)) {
                listOf(ch.lowercaseChar().toString())
            } else {
                buildList {
                    ContactsPinyinTable.defaultSyllables[ch]?.let { base ->
                        if (base.isNotEmpty()) add(base)
                    }
                    val surnameList = if (isPersonName && idx == 0) polyphoneSurnameOverrides[ch] else null
                    if (surnameList != null) {
                        surnameList.forEach { alt -> if (alt !in this) add(alt) }
                    } else {
                        polyphoneGivenCharOverrides[ch]?.forEach { alt -> if (alt !in this) add(alt) }
                    }
                }
            }
            chars.add(ContactCharPinyin(char = ch, syllables = syllables))
        }
        return IndexedContactName(chars)
    }

    internal fun matchIndexedName(
        rawCompactQuery: String,
        indexed: IndexedContactName?,
        allowSingleAsciiPrefix: Boolean,
    ): Int {
        if (indexed == null || indexed.chars.isEmpty()) return 0
        val qChars = rawCompactQuery.toCharArray()
        val m = qChars.size
        val n = indexed.chars.size
        if (m == 0 || m > MAX_NAME_QUERY_CHARS) return 0

        val isSingleAscii = m == 1 && isAsciiAlpha(qChars[0])
        if (isSingleAscii && !allowSingleAsciiPrefix) return 0
        if (qChars.any { it.isDigit() || it == '@' || it == '.' }) return 0

        var bestOverall = 0
        val maxStart = if (isSingleAscii) 0 else (n - 1)
        val nodeBudget = intArrayOf(0)

        fun dfs(
            start: Int,
            charIdx: Int,
            queryIdx: Int,
            exactCount: Int,
            fullSylCount: Int,
            initialCount: Int,
            partialCount: Int,
        ) {
            if (nodeBudget[0]++ >= MAX_DFS_NODES) return
            val i = charIdx
            val q = queryIdx
            if (q == m) {
                val coversEnd = (i == n)
                val score: Int = if (start == 0) {
                    when {
                        coversEnd && exactCount == n -> 340
                        coversEnd && initialCount == 0 && partialCount == 0 ->
                            if (exactCount > 0) 290 + exactCount * 10 else 270
                        coversEnd -> 240 + exactCount * 16 + fullSylCount * 10
                        else -> 175 + exactCount * 22 + fullSylCount * 14 + initialCount * 6 + partialCount * 4
                    }
                } else {
                    if (coversEnd && exactCount == (n - start)) {
                        220
                    } else {
                        115 + exactCount * 20 + fullSylCount * 12 + initialCount * 5 + partialCount * 3
                    }
                }
                if (score > bestOverall) bestOverall = score
                return
            }

            if (i >= n) return
            val item = indexed.chars[i]
            val qc = qChars[q]

            if (qc == item.char) {
                dfs(start, i + 1, q + 1, exactCount + 1, fullSylCount, initialCount, partialCount)
            }

            if (isAsciiAlpha(qc)) {
                for (syl in item.syllables) {
                    val sLen = syl.length
                    if (sLen == 0 || syl[0] != qc) continue

                    // B1: full syllable match
                    if (q + sLen <= m && rawCompactQuery.regionMatches(q, syl, 0, sLen)) {
                        dfs(start, i + 1, q + sLen, exactCount, fullSylCount + 1, initialCount, partialCount)
                    }

                    // B2: single initial letter match
                    if (sLen > 1) {
                        dfs(start, i + 1, q + 1, exactCount, fullSylCount, initialCount + 1, partialCount)
                    }

                    // B3: trailing partial syllable prefix at end of query
                    val remaining = m - q
                    if (remaining >= 2 && remaining < sLen && rawCompactQuery.regionMatches(q, syl, 0, remaining)) {
                        dfs(start, i + 1, m, exactCount, fullSylCount, initialCount, partialCount + 1)
                    }

                    // B4: partial syllable prefix immediately before next non-ASCII character
                    if (sLen > 2) {
                        val maxPrefix = minOf(sLen - 1, m - q - 1)
                        if (maxPrefix >= 2) {
                            for (k in 2..maxPrefix) {
                                if (!isAsciiAlpha(qChars[q + k]) && rawCompactQuery.regionMatches(q, syl, 0, k)) {
                                    dfs(
                                        start,
                                        i + 1,
                                        q + k,
                                        exactCount,
                                        fullSylCount,
                                        initialCount,
                                        partialCount + 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        for (start in 0..maxStart) {
            dfs(start, start, 0, 0, 0, 0, 0)
            if (nodeBudget[0] >= MAX_DFS_NODES) break
        }
        return bestOverall
    }

    private fun scoreDepartmentHeader(
        department: ContactDepartment,
        departmentIndex: IndexedContactName?,
        normalizedFull: String,
        compactNameQuery: String?,
        tokens: List<String>,
        isSingleAsciiLetter: Boolean,
    ): Int {
        if (isSingleAsciiLetter) return 0

        val name = normalize(department.name)
        val shortName = normalize(department.shortName)
        val summary = normalize(department.summary)
        val keywords = department.keywords.map(::normalize)
        val location = normalize(department.officeLocation.orEmpty())
        val email = normalize(department.email.orEmpty())
        val phone = department.mainPhone.orEmpty()
        val digitHaystack = digitsOnly(phone)
        val combined = (listOf(name, shortName, summary, location, email, phone) + keywords).joinToString(" ")

        if (compactNameQuery != null) {
            val deptNameScore = matchIndexedName(compactNameQuery, departmentIndex, allowSingleAsciiPrefix = false)
            if (deptNameScore >= 175) return if (deptNameScore >= 240) 120 else 90
        }

        val allMatched = tokens.all { token ->
            if (isSingleAsciiLetterToken(token)) return@all false
            if (combined.contains(token)) return@all true
            val tokenDigits = digitsOnly(token)
            if (tokenDigits.length >= 4 && digitHaystack.contains(tokenDigits)) return@all true
            val compact = compactNameToken(token)
            compact != null && matchIndexedName(compact, departmentIndex, allowSingleAsciiPrefix = false) >= 175
        }
        if (!allMatched) return 0

        var score = 10
        if (name == normalizedFull || shortName == normalizedFull) score += 90
        else if (name.contains(normalizedFull) || shortName.contains(normalizedFull)) score += 55
        if (normalizedFull in keywords) score += 70
        else if (keywords.any { it.contains(normalizedFull) || (normalizedFull.isNotEmpty() && normalizedFull.contains(it)) }) {
            score += 35
        }
        if (summary.contains(normalizedFull)) score += 25
        val fullDigits = digitsOnly(normalizedFull)
        if (fullDigits.length >= 4 && digitHaystack.contains(fullDigits)) score += 80
        return score
    }

    private fun scoreEntry(
        entry: ContactEntry,
        department: ContactDepartment,
        personIndex: IndexedContactName?,
        departmentIndex: IndexedContactName?,
        normalizedFull: String,
        compactNameQuery: String?,
        tokens: List<String>,
    ): Int {
        val unit = normalize(entry.unit)
        val person = normalize(entry.person.orEmpty())
        val role = normalize(entry.role.orEmpty())
        val duties = normalize(entry.duties)
        val location = normalize(entry.officeLocation.orEmpty())
        val email = normalize(entry.email.orEmpty())
        val entryKeywords = entry.keywords.map(::normalize)
        val phonesJoined = entry.phones.joinToString(" ")
        val digitHaystack = digitsOnly(phonesJoined)

        if (compactNameQuery != null && person.isNotEmpty()) {
            val directNameScore = matchIndexedName(compactNameQuery, personIndex, allowSingleAsciiPrefix = true)
            if (directNameScore > 0) return directNameScore
        }

        if (tokens.size == 1 && isSingleAsciiLetterToken(tokens[0])) return 0

        val deptContext = normalize(
            listOf(department.name, department.shortName, department.keywords.joinToString(" ")).joinToString(" "),
        )
        val entryOwn = (listOf(unit, person, role, duties, location, email, phonesJoined) + entryKeywords).joinToString(" ")
        val combined = "$entryOwn $deptContext"

        var hasDirectEntryHit = false
        var personMatchBonus = 0

        for (token in tokens) {
            var tokenMatchedDirect = false
            var tokenMatchedAnywhere = false
            val tokenIsSingleAscii = isSingleAsciiLetterToken(token)

            val honorific = parseHonorific(token)
            if (honorific != null) {
                if (person.isNotEmpty()) {
                    val coreScore = matchIndexedName(
                        honorific.nameCore.lowercase(Locale.ROOT),
                        personIndex,
                        allowSingleAsciiPrefix = true,
                    )
                    if (coreScore > 0) {
                        tokenMatchedDirect = true
                        tokenMatchedAnywhere = true
                        val roleMatched = honorific.isSpecificRole &&
                            (role.contains(honorific.title) || duties.contains(honorific.title) || unit.contains(honorific.title))
                        val bonus = if (roleMatched) maxOf(coreScore + 65, 275) else coreScore
                        personMatchBonus = maxOf(personMatchBonus, bonus)
                    }
                }
                if (!tokenMatchedDirect && !honorific.isSpecificRole && entryOwn.contains(honorific.nameCore)) {
                    tokenMatchedDirect = true
                    tokenMatchedAnywhere = true
                    personMatchBonus = maxOf(personMatchBonus, 85)
                }
            }

            if (!tokenMatchedDirect && person.isNotEmpty()) {
                val compactToken = compactNameToken(token)
                if (compactToken != null) {
                    val nameScore = matchIndexedName(compactToken, personIndex, allowSingleAsciiPrefix = true)
                    if (nameScore > 0) {
                        tokenMatchedDirect = true
                        tokenMatchedAnywhere = true
                        personMatchBonus = maxOf(personMatchBonus, nameScore)
                    }
                }
            }

            if (!tokenMatchedDirect && !tokenIsSingleAscii) {
                if (entryOwn.contains(token)) {
                    tokenMatchedDirect = true
                    tokenMatchedAnywhere = true
                } else {
                    val tokenDigits = digitsOnly(token)
                    if (tokenDigits.length >= 4 && digitHaystack.contains(tokenDigits)) {
                        tokenMatchedDirect = true
                        tokenMatchedAnywhere = true
                    }
                }
            }

            if (!tokenMatchedAnywhere && !tokenIsSingleAscii) {
                if (combined.contains(token)) {
                    tokenMatchedAnywhere = true
                } else {
                    val compactToken = compactNameToken(token)
                    if (compactToken != null &&
                        matchIndexedName(compactToken, departmentIndex, allowSingleAsciiPrefix = false) >= 175
                    ) {
                        tokenMatchedAnywhere = true
                    }
                }
            }

            if (!tokenMatchedAnywhere) return 0
            if (tokenMatchedDirect) hasDirectEntryHit = true
        }

        if (!hasDirectEntryHit) return 0

        var score = 20 + personMatchBonus
        if (person.isNotEmpty()) {
            when {
                person == normalizedFull -> score = maxOf(score, 340)
                person.startsWith(normalizedFull) -> score = maxOf(score, 210)
                person.contains(normalizedFull) -> score = maxOf(score, 180)
            }
        }

        if (normalizedFull in entryKeywords) {
            score += 100
        } else if (entryKeywords.any {
                it.contains(normalizedFull) || (normalizedFull.length >= 2 && normalizedFull.contains(it))
            }
        ) {
            score += 60
        }
        if (unit.contains(normalizedFull)) score += 55
        if (duties.contains(normalizedFull)) score += 50
        if (location.isNotEmpty() && location.contains(normalizedFull)) score += 75
        if (email.isNotEmpty() && email.contains(normalizedFull)) score += 75
        val fullDigits = digitsOnly(normalizedFull)
        if (fullDigits.length >= 4 && digitHaystack.contains(fullDigits)) score += 130

        for (token in tokens) {
            if (isSingleAsciiLetterToken(token)) continue
            if (entryKeywords.any { it == token }) score += 30
            else if (duties.contains(token) || unit.contains(token) || role.contains(token)) score += 15
        }
        return score
    }

    private fun parseHonorific(token: String): HonorificQuery? {
        for ((suffix, isSpecificRole) in honorificSuffixes) {
            if (!token.endsWith(suffix) || token.length <= suffix.length) continue
            val core = token.dropLast(suffix.length).trim()
            if (core.isNotEmpty()) return HonorificQuery(core, suffix, isSpecificRole)
        }
        return null
    }

    private fun matchesAllTokens(tokens: List<String>, haystack: String, digitHaystack: String): Boolean {
        for (token in tokens) {
            if (haystack.contains(token)) continue
            val tokenDigits = digitsOnly(token)
            if (tokenDigits.length >= 4 && digitHaystack.contains(tokenDigits)) continue
            return false
        }
        return true
    }

    private fun isAsciiAlpha(ch: Char): Boolean =
        (ch in 'a'..'z') || (ch in 'A'..'Z')

    private fun isSingleAsciiLetterToken(token: String): Boolean =
        token.length == 1 && isAsciiAlpha(token[0])

    private fun tokenize(query: String): List<String> {
        val parts = query.trim().split(Regex("[\\s，,、/·]+"))
            .map(::normalize)
            .filter { it.isNotEmpty() }
        return parts.ifEmpty { listOf(normalize(query)) }
    }

    internal fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()

    private fun digitsOnly(text: String): String = text.filter { it.isDigit() }

    private fun compactNameToken(normalizedText: String): String? {
        val stripped = normalizedText.filter { !it.isWhitespace() && it != '\'' && it != '-' }
        if (stripped.isEmpty()) return null
        if (stripped.any { it.isDigit() || it == '@' || it == '.' }) return null
        return stripped.lowercase(Locale.ROOT)
    }

    private fun isPunctuation(ch: Char): Boolean {
        return when (Character.getType(ch)) {
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(),
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            -> true
            else -> false
        }
    }
}
