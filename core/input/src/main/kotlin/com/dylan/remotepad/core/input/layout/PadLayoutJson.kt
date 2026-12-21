package com.dylan.remotepad.core.input.layout

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 佈局的 JSON 匯出匯入（01 §4.2）。
 *
 * 相容規則：未知欄位忽略、缺欄位補預設值、**未知的控件種類只丟掉那一個控件**、
 * [PadLayout.version] 不符直接失敗。
 *
 * 未知 kind 從前是整份失敗，等於「新版存的檔在舊版一定打不開」（15 §2.5 新增
 * `STICK_DPAD_TOGGLE` 之後這會變成常態）。丟掉不認得的控件、其餘照常載入，
 * 使用者至少拿得到八成的佈局，而不是一句「匯入失敗」。
 */
object PadLayoutJson {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
        isLenient = false
    }

    private val pretty = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun encode(layout: PadLayout): String = json.encodeToString(PadLayout.serializer(), layout)

    fun encodePretty(layout: PadLayout): String = pretty.encodeToString(PadLayout.serializer(), layout)

    /**
     * 解析佈局。回傳 [Result.failure] 的情況：JSON 壞掉、必填欄位缺失、
     * 版本不是 [PadLayout.CURRENT_VERSION]、（丟掉未知控件之後）控件清單為空。
     */
    fun decode(text: String): Result<PadLayout> = runCatching {
        val layout = json.decodeFromString(PadLayout.serializer(), dropUnknownKinds(text))
        require(layout.version == PadLayout.CURRENT_VERSION) {
            "unsupported layout version ${layout.version}"
        }
        require(layout.id.isNotBlank()) { "layout id is blank" }
        require(layout.controls.isNotEmpty()) { "layout has no controls" }
        layout.sanitized()
    }

    /**
     * 把 `controls` 裡 kind 不認得的元素先濾掉，其餘原樣交給序列化器。
     *
     * 不是自己手寫整份解析：欄位補預設、未知欄位忽略這些規則還是交給 kotlinx.serialization，
     * 這裡只處理它唯一無法容忍的那一項（enum 沒有這個值就整份丟例外）。
     * 解析不出結構時原樣回傳，讓後面的 decode 去報那個真正的錯。
     */
    private fun dropUnknownKinds(text: String): String {
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return text
        val root = element as? JsonObject ?: return text
        val controls = root["controls"] as? JsonArray ?: return text
        val known = PadControlKind.entries.mapTo(HashSet()) { it.name }
        val kept = controls.filter { item ->
            val kind = (item as? JsonObject)?.get("kind")
            // kind 缺欄位或型別不對時留著，讓序列化器照舊報「必填欄位缺失」
            if (kind !is JsonPrimitive || !kind.isString) true else kind.content in known
        }
        if (kept.size == controls.size) return text
        val patched: MutableMap<String, JsonElement> = LinkedHashMap(root)
        patched["controls"] = JsonArray(kept)
        return json.encodeToString(JsonObject.serializer(), JsonObject(patched))
    }

    /** 只讀版本號，用來在完整解析前判斷是否要提示使用者更新 app。 */
    fun peekVersion(text: String): Int? = runCatching {
        json.parseToJsonElement(text)
    }.getOrNull()?.let { element ->
        (element as? kotlinx.serialization.json.JsonObject)
            ?.get("version")
            ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() }
    }
}
