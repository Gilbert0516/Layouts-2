package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.platform.ParsedStreamInput

/**
 * 輸入欄裡的「貼上」偵測（docs/33 §4.3）：伺服器欄一次多出好幾個字，多半是使用者長按貼上了整串位址。
 * 拆得出「位址＋金鑰」時兩欄分開放，跟按「貼上」鍵一樣。
 */
object PasteRules {

    /**
     * 這次變動新插入的那一段；只多一個字（打字）或只刪字時回 null。
     * 用前後相同的部分去掉兩端，貼在預填位址後面、或選起來整段取代都抓得到。
     */
    fun insertedText(old: String, new: String): String? {
        if (old == new) return null
        val prefix = old.commonPrefixWith(new).length
        val room = minOf(old.length, new.length) - prefix
        var suffix = 0
        while (suffix < room && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
        val inserted = new.substring(prefix, new.length - suffix)
        return inserted.takeIf { it.length >= MIN_PASTE_LENGTH }
    }

    /**
     * 看起來是貼上、而且拆得出位址＋金鑰時回解析結果；否則 null（照一般打字處理）。
     * 先拆插入的那一段（貼在預填位址後面時，整欄會變成兩條黏在一起），拆不出來再拆整欄。
     */
    fun splitPasted(old: String, new: String, parse: (String) -> ParsedStreamInput?): ParsedStreamInput? {
        val inserted = insertedText(old, new) ?: return null
        for (candidate in listOf(inserted, new).distinct()) {
            val parsed = parse(candidate) ?: continue
            if (parsed.url != null && parsed.streamKey != null) return parsed
        }
        return null
    }

    /** 一次多兩個字以上才當貼上：輸入法一次只送一個字（自動完成在網址鍵盤上是關的）。 */
    private const val MIN_PASTE_LENGTH = 2
}
