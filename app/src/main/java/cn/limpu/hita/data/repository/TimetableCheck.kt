package cn.limpu.hita.data.repository

/** 手动检查只允许比对用户当前展示的教务课表，不创建课表、不走覆盖导入。 */
internal enum class TimetableCheckResult(val compared: Boolean = false) {
    NO_PENDING(true), PENDING(true), OBSERVING(true), BASELINE_CREATED(true),
    NOT_DISPLAYED, OWNER_MISMATCH, OTHER_BATCH, NOT_LOGGED_IN, BUSY, DENIED, FAILED,
    OWNER_MISSING, OWNER_CONFLICT, OWNER_CHANGED, IDENTITY_INCOMPLETE,
}

/** 仅保存在本次前台交互中。确认时必须重新从当前登录状态与数据库构造相同的证据。 */
internal data class TimetableRecovery(
    val tableId: String, val name: String, val code: String, val termId: String,
    val previous: String, val current: String, val generation: Long, val epoch: Long,
    val hasWebSession: Boolean, val hasBearer: Boolean, val baselineDigest: String,
    val missingIdentity: Boolean = false,
)

internal class TimetableCheck(
    private val displayed: Set<String>,
    val approved: TimetableRecovery? = null,
) {
    var result = TimetableCheckResult.FAILED
        private set
    var offer: TimetableRecovery? = null
        private set

    fun accepts(tableId: String, isNew: Boolean): Boolean {
        if (!isNew && tableId in displayed && (approved == null || tableId == approved.tableId)) return true
        result = TimetableCheckResult.NOT_DISPLAYED
        return false
    }

    fun failed(message: String?) {
        if (message != null && ("（403）" in message || "(403)" in message || message.trim() == "403")) {
            result = TimetableCheckResult.DENIED
        }
    }

    fun verifiedOwner(owners: List<String>, current: String): Boolean =
        current.isNotBlank() && owners.singleOrNull() == current

    fun canHoldBatch(previous: TimetableHeldBatch?, current: String, table: String): Boolean {
        if (previous == null || (previous.ownerKey == current && previous.timetableId == table)) return true
        result = TimetableCheckResult.OTHER_BATCH
        return false
    }

    fun ownerMismatch(reason: TimetableCheckResult = TimetableCheckResult.OWNER_MISMATCH) {
        result = if (approved != null) TimetableCheckResult.OWNER_CHANGED else reason
    }

    fun acceptsRecovery(evidence: TimetableRecovery): Boolean {
        if (approved == evidence) return true
        if (approved == null) offer = evidence
        ownerMismatch()
        return false
    }

    fun compared(hasBaseline: Boolean, hasPending: Boolean, missing: Boolean) {
        result = when {
            hasPending -> TimetableCheckResult.PENDING
            !hasBaseline -> TimetableCheckResult.BASELINE_CREATED
            missing -> TimetableCheckResult.OBSERVING
            else -> TimetableCheckResult.NO_PENDING
        }
    }

    // 事务可能在比对完成后回滚，过期回调也不能报告成功。
    fun finish(status: AutoImportResult) = when (status) {
        AutoImportResult.NOT_LOGGED_IN -> TimetableCheckResult.NOT_LOGGED_IN
        AutoImportResult.SKIPPED_IN_PROGRESS -> TimetableCheckResult.BUSY
        AutoImportResult.SUCCESS -> result
        AutoImportResult.FAILED -> if (result.compared) TimetableCheckResult.FAILED else result
    }
}
