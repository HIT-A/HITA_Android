package cn.limpu.hita.data.source.preference

import android.content.Context

/** 首页只记住卡片正文是否折叠，与底栏入口和当前课表分开。 */
internal class TodaySummaryStore(context: Context) {
    enum class Card(val key: String) { EXAMS("exams"), HOMEWORK("homework") }

    private val prefs = context.applicationContext.getSharedPreferences("today_summary_collapsed", Context.MODE_PRIVATE)

    fun collapsed(card: Card): Boolean = prefs.getBoolean(card.key, false)

    fun setCollapsed(card: Card, collapsed: Boolean) {
        prefs.edit().putBoolean(card.key, collapsed).apply()
    }
}
