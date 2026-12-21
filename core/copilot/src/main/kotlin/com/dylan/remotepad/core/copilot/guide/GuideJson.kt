package com.dylan.remotepad.core.copilot.guide

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 攻略庫的 JSON 編解碼（docs/23/08 §3.6）：手寫 JsonObject，不建 @Serializable class，R8 不用加規則。
 * 解碼一律寬鬆：缺欄位給預設、整份必要欄位（id、topic、至少一版）缺了才回 null，壞檔由呼叫端跳過。
 */
object GuideJson {
    private const val FORMAT = 1

    fun encode(guide: Guide): JsonObject = buildJsonObject {
        put("format", FORMAT)
        put("id", guide.id)
        guide.gameName?.let { put("gameName", it) }
        put("topic", guide.topic)
        put("provider", guide.providerId)
        put("model", guide.model)
        put("createdAt", guide.createdAt)
        put("updatedAt", guide.updatedAt)
        putJsonArray("versions") {
            guide.versions.forEach { v ->
                addJsonObject {
                    put("markdown", v.markdown)
                    putJsonArray("sources") {
                        v.sources.forEach { s ->
                            addJsonObject {
                                put("url", s.url)
                                s.title?.let { put("title", it) }
                            }
                        }
                    }
                    put("createdAt", v.createdAt)
                    put("searched", v.searched)
                    v.searchSuggestionsHtml?.let { put("searchSuggestionsHtml", it) }
                }
            }
        }
        putJsonArray("followUps") {
            guide.followUps.forEach { f ->
                addJsonObject {
                    put("q", f.question)
                    put("a", f.answer)
                    put("withFrame", f.withFrame)
                    put("createdAt", f.createdAt)
                }
            }
        }
        putJsonArray("checkedSteps") { guide.checkedSteps.sorted().forEach { add(JsonPrimitive(it)) } }
    }

    fun decode(obj: JsonObject): Guide? {
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val topic = obj.str("topic") ?: return null
        val versions = obj.arr("versions")?.objects()?.mapNotNull { v ->
            val markdown = v.str("markdown") ?: return@mapNotNull null
            GuideVersion(
                markdown = markdown,
                sources = v.arr("sources")?.objects()?.mapNotNull { s ->
                    s.str("url")?.let { GuideSource(it, s.str("title")) }
                }.orEmpty(),
                createdAt = v.long("createdAt") ?: 0L,
                searched = v.bool("searched") ?: false,
                searchSuggestionsHtml = v.str("searchSuggestionsHtml"),
            )
        }.orEmpty()
        if (versions.isEmpty()) return null
        val createdAt = obj.long("createdAt") ?: versions.first().createdAt
        return Guide(
            id = id,
            gameName = obj.str("gameName"),
            topic = topic,
            providerId = obj.str("provider").orEmpty(),
            model = obj.str("model").orEmpty(),
            createdAt = createdAt,
            updatedAt = obj.long("updatedAt") ?: createdAt,
            versions = versions,
            followUps = obj.arr("followUps")?.objects()?.mapNotNull { f ->
                val q = f.str("q") ?: return@mapNotNull null
                GuideFollowUp(q, f.str("a").orEmpty(), f.bool("withFrame") ?: false, f.long("createdAt") ?: 0L)
            }.orEmpty(),
            checkedSteps = obj.arr("checkedSteps")?.mapNotNull { (it as? JsonPrimitive)?.content?.toIntOrNull() }?.toSet().orEmpty(),
        )
    }

    fun encodeIndex(summaries: List<GuideSummary>): JsonArray = buildJsonArray {
        summaries.forEach { s ->
            addJsonObject {
                put("id", s.id)
                s.gameName?.let { put("gameName", it) }
                put("topic", s.topic)
                put("updatedAt", s.updatedAt)
                put("searched", s.searched)
            }
        }
    }

    fun decodeIndex(array: JsonArray): List<GuideSummary> = array.objects().mapNotNull { o ->
        val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        GuideSummary(id, o.str("gameName"), o.str("topic").orEmpty(), o.long("updatedAt") ?: 0L, o.bool("searched") ?: false)
    }

    fun encodeToString(guide: Guide): String = encode(guide).toString()

    fun decodeFromString(text: String): Guide? = parseJsonObject(text)?.let { decode(it) }

    fun decodeIndexFromString(text: String): List<GuideSummary>? = try {
        (Json.parseToJsonElement(text) as? JsonArray)?.let { decodeIndex(it) }
    } catch (_: Exception) {
        null
    }
}
