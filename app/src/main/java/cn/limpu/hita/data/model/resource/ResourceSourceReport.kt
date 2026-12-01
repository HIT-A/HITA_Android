package cn.limpu.hita.data.model.resource

import androidx.annotation.StringRes
import cn.limpu.hita.R

enum class SearchSource {
    HOA, HITCS, FIREWORKS;

    /** 与结果卡片上的来源标签一致，便于用户把失败提示对回具体来源。 */
    @get:StringRes
    val displayTagRes: Int
        get() = when (this) {
            HOA -> R.string.external_resource_source_hoa
            HITCS -> R.string.external_resource_source_hitcs
            FIREWORKS -> R.string.external_resource_source_fireworks
        }
}

enum class ResourceSourceStatus { OK, EMPTY, FAILED }

data class ResourceSourceReport(
    val source: SearchSource,
    val status: ResourceSourceStatus,
    val count: Int,
)

data class ExternalSearchResult(
    val items: List<ExternalCourseItem>,
    val reports: List<ResourceSourceReport>,
)

data class UnifiedSearchResult(
    val items: List<UnifiedResourceItem>,
    val reports: List<ResourceSourceReport>,
)
