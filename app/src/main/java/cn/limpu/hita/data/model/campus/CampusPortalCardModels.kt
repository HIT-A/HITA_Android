package cn.limpu.hita.data.model.campus

import cn.limpu.hita.data.model.eas.EASToken

/** 本部校园卡单条消费流水（金额为负的分值，仅消费类支出，不含充值/退款）。 */
data class PortalCardTransaction(
    val id: String,
    val amountCents: Int,
    val occurredAtText: String,
    val merchant: String,
    val method: String,
)

/** 本部校园卡近 7 天/本周/本月消费汇总；不含身份证、银行卡号等敏感字段。 */
data class PortalCardSpending(
    val count: Int,
    val skipped: Int,
    val totalCents: Int,
    val todayCents: Int,
    val weekCents: Int,
    val monthCents: Int,
    val dailyCents: List<Int>,
    val transactions: List<PortalCardTransaction>,
) {
    val yesterdayCents: Int
        get() = if (dailyCents.size == 7) dailyCents[5] else 0

    fun mergeTransactions(previous: List<PortalCardTransaction>, limit: Int = 1000): PortalCardSpending {
        if (previous.isEmpty()) return this
        val seen = HashSet<String>()
        val combined = ArrayList<PortalCardTransaction>(minOf(limit, transactions.size + previous.size))
        for (tx in transactions + previous) {
            val key = "${tx.occurredAtText}|${tx.amountCents}|${tx.merchant}|${tx.method}"
            if (seen.add(key)) combined.add(tx)
        }
        combined.sortWith(compareByDescending<PortalCardTransaction> { it.occurredAtText })
        return copy(transactions = combined.take(limit))
    }
}

/** 本部/威海校园卡按校区与账号隔离的非敏感快照。 */
data class CampusPortalCardSnapshot(
    val campus: EASToken.Campus,
    val ownerKey: String,
    val balanceCents: Int,
    val statusText: String,
    val spending: PortalCardSpending? = null,
    val fetchedAtMillis: Long,
) {
    companion object {
        fun formatCents(cents: Int): String {
            val sign = if (cents < 0) "-" else ""
            val abs = kotlin.math.abs(cents.toLong())
            return "%s%d.%02d".format(sign, abs / 100, abs % 100)
        }
    }
}

sealed interface WeihaiCardPollResult {
    data object Pending : WeihaiCardPollResult
    data object Guest : WeihaiCardPollResult
    data object AuthExpired : WeihaiCardPollResult
    data object AccountMismatch : WeihaiCardPollResult
    data object Failed : WeihaiCardPollResult
    data class Balance(val cents: Int) : WeihaiCardPollResult
}

sealed interface BenbuCardBalanceResult {
    data class Ready(val cents: Int, val statusText: String) : BenbuCardBalanceResult
    data object NotReady : BenbuCardBalanceResult
    data object AccountMismatch : BenbuCardBalanceResult
}
