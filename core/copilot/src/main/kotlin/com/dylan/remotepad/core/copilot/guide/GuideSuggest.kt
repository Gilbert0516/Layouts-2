package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotClient
import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotEvent
import com.dylan.remotepad.core.copilot.client.CopilotFrame
import com.dylan.remotepad.core.copilot.client.CopilotRequest
import com.dylan.remotepad.core.copilot.client.CopilotUsage
import com.dylan.remotepad.core.copilot.client.JsonSchemaSpec
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import javax.inject.Inject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 一次「認遊戲＋出主題」要的東西。[frame] 與 [hintGame] 至少要有一個，不然沒東西可判斷。 */
data class GuideSuggestRequest(
    val config: ProviderConfig,
    val frame: CopilotFrame?,
    /** 主機回報的遊戲名或使用者填的；可能過期（上次在玩的），只當提示。 */
    val hintGame: String?,
    val isPs5: Boolean,
    /** 要模型用的語言的英文名，例如 "Traditional Chinese"。 */
    val languageName: String,
    /** 這款遊戲已經查過的主題，請模型別再給一樣的。 */
    val recentTopics: List<String> = emptyList(),
)

/**
 * @param game 模型認出的遊戲名；看不出來（主畫面、選單、太模糊）就是 null。
 * @param topics 3 到 [GuideSuggester.MAX_TOPICS] 個短主題，使用者語言；空表示模型沒給。
 */
data class GuideSuggestion(val game: String?, val topics: List<String>, val usage: CopilotUsage?)

sealed interface GuideSuggestResult {
    data class Ok(val suggestion: GuideSuggestion) : GuideSuggestResult
    data class Failed(val error: CopilotError) : GuideSuggestResult
}

/**
 * 攻略面板的「認遊戲＋預設主題」：一次看圖請求，不搜網路（要快、要便宜，搜網路留給真正的研究）。
 * 走 [CopilotClient.complete] 的 JSON 模式，四家服務商都通；回覆防禦式解析。
 */
class GuideSuggester @Inject constructor(
    private val client: CopilotClient,
) {
    suspend fun suggest(request: GuideSuggestRequest): GuideSuggestResult {
        val event = client.complete(
            CopilotRequest(
                config = request.config,
                system = system(request),
                history = emptyList(),
                question = question(request),
                frames = listOfNotNull(request.frame),
                maxTokens = MAX_TOKENS,
                jsonSchema = SCHEMA,
                lowLatency = true,
            ),
        )
        return when (event) {
            is CopilotEvent.Done -> parse(event.text)?.copy(usage = event.usage)?.let { GuideSuggestResult.Ok(it) }
                ?: GuideSuggestResult.Failed(CopilotError.Malformed("suggest json"))
            is CopilotEvent.Failed -> GuideSuggestResult.Failed(event.error)
            is CopilotEvent.Text -> GuideSuggestResult.Failed(CopilotError.Malformed("stream event"))
        }
    }

    companion object {
        /** 提示詞版本，改了就加一（埋點對照）。 */
        const val VERSION: Int = 1

        const val MAX_TOPICS: Int = 6

        /** 一個主題最多幾個字元：晶片是單行，太長的直接丟掉不截斷（截斷了語意會壞）。 */
        private const val MAX_TOPIC_CHARS = 40

        private const val MAX_TOKENS = 512

        internal fun system(request: GuideSuggestRequest): String = buildString {
            val console = if (request.isPs5) "PS5" else "PS4"
            append("You help a player who is playing on their $console and wants a walkthrough. ")
            append("Look at the screenshot of their screen and work out which game it is ")
            append("from the HUD, menus, logos, art style and any visible text.\n")
            append("- If a host-reported title is given and the screen is consistent with it, use that title. ")
            append("It can be stale, so trust the screen when they clearly disagree.\n")
            append("- If you cannot tell (console home screen, store, generic menu, black or blurry frame), set game to null.\n")
            append("- Use the game's official English title, or the official title in ${request.languageName} if one is well known.\n\n")
            append("Then suggest 4 to $MAX_TOPICS walkthrough topics the player is most likely to want right now.\n")
            append("- Be specific to this game: name real bosses, areas, quests, mechanics or collectibles from it ")
            append("(\"How to beat Margit\" rather than \"Boss fight\").\n")
            append("- Put topics about what is on screen first (the current area, boss, quest or menu), then common ones for the game.\n")
            append("- If the game is unknown, give general topics instead.\n")
            append("- Each topic is a short phrase of at most 6 words (count each CJK character as half a word, at most 12 characters), ")
            append("in ${request.languageName}, no numbering, no punctuation at the end.\n")
            append("- Never suggest cheats, exploits that risk a ban, or spending real money.")
        }

        internal fun question(request: GuideSuggestRequest): String = buildString {
            val hint = request.hintGame?.trim()?.takeIf { it.isNotEmpty() }
            append("Host-reported title: ").append(hint ?: "none").append('\n')
            if (request.recentTopics.isNotEmpty()) {
                append("Already researched, do not repeat: ")
                append(request.recentTopics.joinToString("; ")).append('\n')
            }
            if (request.frame == null) append("No screenshot is available; rely on the title.\n")
            append("Reply with the game and topics.")
        }

        internal val SCHEMA: JsonSchemaSpec = JsonSchemaSpec(
            name = "guide_suggestion",
            schema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("game") {
                        putJsonArray("type") {
                            add("string")
                            add("null")
                        }
                        put("description", "Game title, or null if it cannot be identified")
                    }
                    putJsonObject("topics") {
                        put("type", "array")
                        putJsonObject("items") { put("type", "string") }
                        put("description", "4 to $MAX_TOPICS short walkthrough topics")
                    }
                }
                putJsonArray("required") {
                    add("game")
                    add("topics")
                }
            },
        )

        /** 模型偶爾包 ``` 圍欄、或在 JSON 前後多說一句：取第一個 `{` 到最後一個 `}`。 */
        internal fun parse(text: String): GuideSuggestion? {
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val json: JsonObject = parseJsonObject(text.substring(start, end + 1)) ?: return null
            val game = json.str("game")?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) && !it.equals("unknown", ignoreCase = true) }
            val topics = json.arr("topics").orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                .map { it.trim().trimStart('-', '•', '*', ' ').trimEnd('.', '。', '!', '！', '?', '？').trim() }
                .filter { it.isNotEmpty() && it.length <= MAX_TOPIC_CHARS }
                .distinctBy { it.lowercase() }
                .take(MAX_TOPICS)
            if (game == null && topics.isEmpty()) return null
            return GuideSuggestion(game = game, topics = topics, usage = null)
        }
    }
}
