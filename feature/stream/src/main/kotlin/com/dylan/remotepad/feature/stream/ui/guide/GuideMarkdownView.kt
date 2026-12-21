package com.dylan.remotepad.feature.stream.ui.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.copilot.guide.Block
import com.dylan.remotepad.core.copilot.guide.Inline
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R

/**
 * 攻略版型的 Markdown 渲染（docs/23/08 §3.5）。輸入是 `GuideMarkdown.parse` 的結果。
 *
 * - 標題：`#` 用 title、`##` 用 titleSmall、其餘用 body 粗體。
 * - 引用：左側 2dp 色條 + 次要色文字（版型裡是一句話結論）。
 * - [stepsIndex] 指到的有序清單每項前放 checkbox（[checked] 是已勾項目，0 起算）；
 *   [onToggleStep] 為 null 時（看舊版、或新版還在寫）只顯示編號不能勾。
 * - 連結用主色、點了交給 [onOpenUrl]（呼叫端負責壓住 PiP 與埋點）。
 */
@Composable
internal fun GuideMarkdownView(
    blocks: List<Block>,
    checked: Set<Int>,
    stepsIndex: Int,
    onToggleStep: ((Int) -> Unit)?,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val type = RemotePadTheme.type
    val body = type.body.localized()
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEachIndexed { index, block ->
            when (block) {
                is Block.Heading -> {
                    val style = when (block.level) {
                        1 -> type.title.localized()
                        2 -> type.titleSmall.localized()
                        else -> body.copy(fontWeight = FontWeight.Bold)
                    }
                    InlineText(
                        inlines = block.inlines,
                        style = style,
                        color = colors.text,
                        onOpenUrl = onOpenUrl,
                        modifier = Modifier.padding(top = if (block.level <= 2 && index > 0) 6.dp else 0.dp),
                    )
                }

                is Block.Paragraph -> InlineText(block.inlines, body, colors.text, onOpenUrl)

                is Block.Quote -> Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(colors.primary),
                    )
                    InlineText(
                        inlines = block.inlines,
                        style = body,
                        color = colors.textSecondary,
                        onOpenUrl = onOpenUrl,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }

                is Block.BulletList -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    block.items.forEach { item ->
                        ListRow(marker = "•", inlines = item, style = body, color = colors.text, onOpenUrl = onOpenUrl)
                    }
                }

                is Block.OrderedList -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val isSteps = index == stepsIndex
                    block.items.forEachIndexed { k, item ->
                        if (isSteps) {
                            StepRow(
                                number = block.start + k,
                                inlines = item,
                                checked = k in checked,
                                onToggle = onToggleStep?.let { toggle -> { toggle(k) } },
                                style = body,
                                onOpenUrl = onOpenUrl,
                            )
                        } else {
                            ListRow(
                                marker = "${block.start + k}.",
                                inlines = item,
                                style = body,
                                color = colors.text,
                                onOpenUrl = onOpenUrl,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListRow(
    marker: String,
    inlines: List<Inline>,
    style: TextStyle,
    color: Color,
    onOpenUrl: (String) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = marker, style = style, color = RemotePadTheme.colors.textSecondary, modifier = Modifier.widthIn(min = 14.dp))
        InlineText(inlines, style, color, onOpenUrl, Modifier.weight(1f))
    }
}

/** 步驟項目：checkbox ＋ 編號 ＋ 文字；整列可點，勾了變刪除線與次要色。 */
@Composable
private fun StepRow(
    number: Int,
    inlines: List<Inline>,
    checked: Boolean,
    onToggle: (() -> Unit)?,
    style: TextStyle,
    onOpenUrl: (String) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val state = stringResource(if (checked) R.string.copilot_guide_step_done else R.string.copilot_guide_step_todo)
    val rowModifier = if (onToggle != null) {
        Modifier
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { stateDescription = state }
    } else {
        Modifier.semantics { stateDescription = state }
    }
    Row(
        modifier = Modifier.fillMaxWidth().then(rowModifier),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(
            checked = checked,
            // 整列已經是 toggleable：checkbox 自己不收點擊，免得 TalkBack 唸兩個節點
            onCheckedChange = null,
            enabled = onToggle != null,
            colors = CheckboxDefaults.colors(
                checkedColor = colors.primary,
                uncheckedColor = colors.outline,
                checkmarkColor = colors.onPrimary,
                disabledCheckedColor = colors.primary.copy(alpha = 0.5f),
                disabledUncheckedColor = colors.outline.copy(alpha = 0.5f),
            ),
            modifier = Modifier.padding(end = 6.dp).size(CHECKBOX_SIZE),
        )
        val textColor = if (checked) colors.textMuted else colors.text
        InlineText(
            inlines = inlines,
            prefix = "$number. ",
            style = if (checked) style.copy(textDecoration = TextDecoration.LineThrough) else style,
            color = textColor,
            onOpenUrl = onOpenUrl,
            modifier = Modifier.weight(1f).padding(top = 2.dp),
        )
    }
}

@Composable
private fun InlineText(
    inlines: List<Inline>,
    style: TextStyle,
    color: Color,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    prefix: String = "",
) {
    val linkColor = RemotePadTheme.colors.primaryBright
    val text = remember(inlines, prefix, linkColor, onOpenUrl) { annotate(inlines, prefix, linkColor, onOpenUrl) }
    Text(text = text, style = style, color = color, modifier = modifier)
}

private fun annotate(
    inlines: List<Inline>,
    prefix: String,
    linkColor: Color,
    onOpenUrl: (String) -> Unit,
): AnnotatedString = buildAnnotatedString {
    append(prefix)
    val linkStyles = TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
    for (inline in inlines) {
        when (inline) {
            is Inline.Text -> append(inline.text)
            is Inline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(inline.text) }
            is Inline.Link -> {
                val url = inline.url
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    withLink(
                        LinkAnnotation.Url(url = url, styles = linkStyles) { onOpenUrl(url) },
                    ) { append(inline.text.ifBlank { url }) }
                } else {
                    // 不是網址（半截或模型亂寫）：只顯示文字
                    append(inline.text)
                }
            }
        }
    }
}

/** checkbox 的視覺尺寸；整列可點，點擊區不靠它。 */
private val CHECKBOX_SIZE = 24.dp
