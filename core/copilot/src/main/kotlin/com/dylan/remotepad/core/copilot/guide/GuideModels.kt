package com.dylan.remotepad.core.copilot.guide

/** 攻略的一個版本（首次研究、重新研究、追問改寫各產生一版）。 */
data class GuideVersion(
    val markdown: String,
    val sources: List<GuideSource>,
    val createdAt: Long,
    val searched: Boolean,
    val searchSuggestionsHtml: String?,
)

/** 一則追問短答（改寫成新版的追問不進這裡）。 */
data class GuideFollowUp(val question: String, val answer: String, val withFrame: Boolean, val createdAt: Long)

/**
 * 一份攻略（docs/23/08 §3.6）。不含畫面、不含 key。
 * [checkedSteps] 是最新版步驟清單裡已勾的項目（0 起算），出新版時清空。
 */
data class Guide(
    val id: String,
    val gameName: String?,
    val topic: String,
    val providerId: String,
    val model: String,
    val createdAt: Long,
    val updatedAt: Long,
    val versions: List<GuideVersion>,
    val followUps: List<GuideFollowUp>,
    val checkedSteps: Set<Int>,
) {
    val latest: GuideVersion? get() = versions.lastOrNull()
}

/** 攻略庫列表的一列（index.json 的內容）。 */
data class GuideSummary(
    val id: String,
    val gameName: String?,
    val topic: String,
    val updatedAt: Long,
    val searched: Boolean,
)

fun Guide.toSummary(): GuideSummary =
    GuideSummary(id, gameName, topic, updatedAt, latest?.searched ?: false)
