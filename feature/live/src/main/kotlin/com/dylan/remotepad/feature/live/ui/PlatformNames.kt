package com.dylan.remotepad.feature.live.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier
import com.dylan.remotepad.feature.live.R

/**
 * 畫面上顯示的平台名。平台名是專有名詞、目錄裡直接寫（docs/28 §6.3），唯獨自訂位址那一格不是名字，
 * 是一句描述（目錄裡寫死英文 "Custom RTMP"），要走可翻譯的字串。看層級不看 id：遠端目錄換了 id 也一樣。
 */
@Composable
internal fun PlatformEntry.displayName(): String =
    if (tier == PlatformTier.CUSTOM) stringResource(R.string.live_custom_platform_name) else name
