package com.dylan.remotepad.feature.doctor.model

import androidx.annotation.StringRes

/**
 * 單項檢測結果（02 §7：每項有 status、detail、fix 三欄）。
 *
 * - [PASS] 綠燈
 * - [WARN] 黃燈：能用，但體驗會差
 * - [FAIL] 紅燈：這條路走不通
 * - [SKIPPED] 這台裝置或這次條件下測不到（缺主機、系統不回報）
 */
enum class CheckStatus {
    PASS,
    WARN,
    FAIL,
    SKIPPED,
    ;

    /** 需要使用者處理的兩種狀態。 */
    val isIssue: Boolean get() = this == WARN || this == FAIL
}

/**
 * 修法底下那顆「直接去做」的按鈕要去哪裡。
 *
 * 只描述目的地，不碰導航：feature 看不到 app 的路由（04 §2.2），實際跳轉由畫面拿 app 給的回呼做；
 * app 沒接回呼時按鈕整顆不出現，修法文字照樣看得到。
 */
enum class CheckAction {
    /** 設定頁（PSN 連線代理在那裡）。 */
    OPEN_SETTINGS,

    /** 路由器埠轉發頁，帶著這一輪檢查的主機。 */
    OPEN_PORT_FORWARD,
}

/**
 * 一列檢測結果。文字全部以資源 id 保存，複製報告與畫面共用同一份資料。
 *
 * @param id 穩定的機器可讀識別字，寫進 JSON 報告。
 * @param detailArgs [detailRes] 的格式化參數；型別要對得上模板裡的 %s／%d，
 *   傳錯型別 `String.format` 會丟 IllegalFormatConversionException。
 * @param value 右側顯示的數值（例如「12 ms」）；沒有時為 null。
 * @param action 修法底下的行動按鈕；只在有 [fixRes] 時才會顯示。
 */
data class CheckItem(
    val id: String,
    val status: CheckStatus,
    @param:StringRes val titleRes: Int,
    @param:StringRes val detailRes: Int,
    val detailArgs: List<Any> = emptyList(),
    @param:StringRes val fixRes: Int? = null,
    val value: String? = null,
    val action: CheckAction? = null,
) {
    /** 依 [resolver] 取出這一列已格式化的說明文字。 */
    fun detailText(resolver: (Int) -> String): String {
        val template = resolver(detailRes)
        if (detailArgs.isEmpty()) return template
        return runCatching { String.format(template, *detailArgs.toTypedArray()) }
            .getOrDefault(template)
    }

    /** 依 [resolver] 取出修法文字；沒有修法時 null。 */
    fun fixText(resolver: (Int) -> String): String? = fixRes?.let(resolver)
}

/**
 * 報告純文字版本的固定標籤；正式使用時由畫面從 strings.xml 帶入已在地化的字串。
 *
 * @param generatedValue 已格式化的產生時間；留白時退回顯示毫秒時間戳。
 * @param summary 已格式化的結論行（「All good」或「n issues」）。
 */
data class ReportLabels(
    val title: String,
    val consoleLabel: String,
    val generatedLabel: String,
    val generatedValue: String,
    val summary: String,
    val fixLabel: String,
) {
    companion object {
        /** 單測與極端情況的英文兜底，正式路徑不會用到。 */
        val Default: ReportLabels = ReportLabels(
            title = "Connection doctor",
            consoleLabel = "Console",
            generatedLabel = "Generated",
            generatedValue = "",
            summary = "",
            fixLabel = "Fix",
        )
    }
}

/**
 * 一次檢測的完整報告（01 §4.5「複製報告」、02 §7 報告格式）。
 *
 * 依 04 §5.4：報告只帶主機暱稱與內網位址，不含 Account ID 或其他識別資訊。
 */
data class DoctorReport(
    val items: List<CheckItem>,
    val generatedAt: Long,
    val hostNickname: String? = null,
) {

    /** 需要處理的項目數（WARN 加 FAIL）。 */
    fun issueCount(): Int = items.count { it.status.isIssue }

    /** 整份報告的結論：有任何 FAIL 就 FAIL，其次 WARN，都沒有就 PASS。 */
    fun summary(): CheckStatus = when {
        items.any { it.status == CheckStatus.FAIL } -> CheckStatus.FAIL
        items.any { it.status == CheckStatus.WARN } -> CheckStatus.WARN
        else -> CheckStatus.PASS
    }

    /**
     * 機器可讀報告（02 §7）：每項都有 `status`、`detail`、`fix` 三欄。
     * 手寫序列化而非 `org.json`，這樣同一份程式碼在 JVM 單測裡也跑得起來。
     */
    fun toJson(resolver: (Int) -> String = FallbackResolver): String = buildString {
        append("{")
        append("\"generatedAt\":").append(generatedAt).append(',')
        append("\"host\":").append(jsonString(hostNickname)).append(',')
        append("\"summary\":").append(jsonString(summary().name)).append(',')
        append("\"issues\":").append(issueCount()).append(',')
        append("\"items\":[")
        items.forEachIndexed { index, item ->
            if (index > 0) append(',')
            append("{")
            append("\"id\":").append(jsonString(item.id)).append(',')
            append("\"status\":").append(jsonString(item.status.name)).append(',')
            append("\"detail\":").append(jsonString(item.detailText(resolver))).append(',')
            append("\"fix\":").append(jsonString(item.fixText(resolver)))
            item.value?.let { append(",\"value\":").append(jsonString(it)) }
            append("}")
        }
        append("]}")
    }

    /**
     * 只有項目 id 與燈號的摘要，一列一項（附在「分享診斷記錄」的最前面）。
     *
     * 刻意不帶 detail 與 value：子網段那一列的說明裡有手機與主機的位址，公網 IPv4 那一列的值
     * 就是公網位址；遠端診斷那份已經遮罩過，這裡不能從後門再漏出去。
     */
    fun statusSummary(): String = items.joinToString(separator = "\n") { "${it.id}: ${it.status.name}" }

    /** 人話摘要（01 §4.5「複製報告」貼進郵件或論壇用）。 */
    fun toPlainText(
        resolver: (Int) -> String = FallbackResolver,
        labels: ReportLabels = ReportLabels.Default,
    ): String = buildString {
        appendLine(labels.title)
        hostNickname?.takeIf { it.isNotBlank() }?.let { appendLine("${labels.consoleLabel}: $it") }
        val generated = labels.generatedValue.ifBlank { generatedAt.toString() }
        appendLine("${labels.generatedLabel}: $generated")
        appendLine(labels.summary.ifBlank { "${issueCount()} issues" })
        appendLine()
        items.forEachIndexed { index, item ->
            val number = (index + 1).toString().padStart(2, '0')
            append(number).append(" [").append(item.status.name).append("] ")
            appendLine(resolver(item.titleRes))
            append("   ").appendLine(item.detailText(resolver))
            item.value?.let { append("   ").appendLine(it) }
            item.fixText(resolver)?.let {
                append("   ").append(labels.fixLabel).append(": ").appendLine(it)
            }
        }
    }

    companion object {
        /** 沒有給 resolver 時的兜底：只印資源 id，方便單測辨認。 */
        val FallbackResolver: (Int) -> String = { res -> "@$res" }
    }
}

private fun jsonString(value: String?): String {
    if (value == null) return "null"
    val builder = StringBuilder(value.length + 2)
    builder.append('"')
    for (char in value) {
        when (char) {
            '"' -> builder.append("\\\"")
            '\\' -> builder.append("\\\\")
            '\n' -> builder.append("\\n")
            '\r' -> builder.append("\\r")
            '\t' -> builder.append("\\t")
            else -> if (char < ' ') {
                builder.append("\\u").append(char.code.toString(16).padStart(4, '0'))
            } else {
                builder.append(char)
            }
        }
    }
    builder.append('"')
    return builder.toString()
}
