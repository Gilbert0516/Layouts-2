package com.dylan.remotepad.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.BuildConfig
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.ui.components.ProTag
import com.common.corekit.billing.ProManager
import com.dylan.remotepad.core.ui.components.RpChevronEndIcon
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient

/**
 * 設定頁（01 §6、05 §9 設定列）。分區順序：Pro、Consoles、Streaming、Controller、
 * Network、Privacy、Appearance、About。版本與開源授權兩列已移到關於頁（02 §2.1）。
 *
 * @param onOpenQuality 進畫質頁。
 * @param onOpenPrivacy 進隱私頁。
 * @param onOpenAbout 進關於頁。
 * @param onOpenPortForward 進路由器埠轉發頁（07 §4）。醫生的 UPnP 修法文案指到「設定 →
 * 路由器埠轉發」，這一列就是那個落點；沒有它那句話會指到一個不存在的地方（10 §2 P1-4）。
 * @param onOpenCopilot 進 AI 副駕駛設定頁（docs/23/06 §3.6）。
 * @param onOpenPaywall 開付費牆，參數為來源代號（04 §5.5，本頁固定為 `settings`）。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenHosts: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenLayouts: () -> Unit,
    onOpenGamepads: () -> Unit,
    onOpenDoctor: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenRemoteMatch: () -> Unit,
    onOpenPortForward: () -> Unit,
    onOpenCopilot: () -> Unit,
    /** 直播的目的地管理（docs/28 §4.3）。 */
    onOpenLiveDestinations: () -> Unit,
    onOpenLiveScene: () -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val theme by viewModel.theme.collectAsStateWithLifecycle()
    val analyticsEnabled by viewModel.analyticsEnabled.collectAsStateWithLifecycle()
    val portGuessing by viewModel.portGuessing.collectAsStateWithLifecycle()
    val remotePreferLocal by viewModel.remotePreferLocal.collectAsStateWithLifecycle()
    val cellularAuto720p by viewModel.cellularAuto720p.collectAsStateWithLifecycle()
    val stream by viewModel.streamSettings.collectAsStateWithLifecycle()
    val isPro by viewModel.isPro.collectAsStateWithLifecycle()
    val effective by viewModel.effectiveQuality.collectAsStateWithLifecycle()
    val pipOnLeave by viewModel.pipOnLeave.collectAsStateWithLifecycle()
    val pipLocked by viewModel.pipLocked.collectAsStateWithLifecycle()
    val psnProxyMode by viewModel.psnProxyMode.collectAsStateWithLifecycle()
    val psnManualProxy by viewModel.psnManualProxy.collectAsStateWithLifecycle()
    var psnProxyDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.refreshProState() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RemotePadTheme.colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.settings_title),
            actions = { TextActionButton(text = stringResource(R.string.action_back), onClick = onBack) },
        )

        // 1. Pro 入口：04 §5.5 的第四個付費點。
        // 付費下載版整區不渲染（17 D3）：沒有內購，「已解鎖 Pro」與「升級」兩種寫法都只會讓人
        // 以為還有東西要買；區塊留著給 relaypad.edition=free 的版本。
        // 17 D10：免費版也只在真的有功能在賣時才渲染。既有功能全部免費，賣的只有直播那一組；
        // live_watermark_paid 預設開，所以免費版預設就會出現（docs/28 §9.7）
        if (viewModel.proOffered) {
            SectionLabel(text = stringResource(R.string.settings_section_pro))
            if (isPro) {
                SettingRow(
                    title = stringResource(R.string.settings_row_pro_unlocked),
                    subtitle = stringResource(R.string.settings_row_pro_unlocked_subtitle),
                    trailing = { ProTag() },
                )
            } else {
                SettingRow(
                    title = stringResource(R.string.settings_row_pro),
                    // 現在賣的只有直播這一組（docs/28 §9.7）；舊的副標列的是 17 D10 起已經免費的串流功能。
                    // 早期用戶的進階功能本來就免費，副標只講浮水印
                    subtitle = stringResource(
                        if (viewModel.liveAdvancedOffered) {
                            R.string.live_pro_settings_subtitle
                        } else {
                            R.string.live_pro_settings_subtitle_early
                        },
                    ),
                    onClick = { viewModel.openPaywall(onOpenPaywall) },
                    trailing = { ProTag() },
                )
            }
        }

        // 2. Consoles
        SectionLabel(text = stringResource(R.string.settings_section_consoles))
        SettingRow(
            title = stringResource(R.string.settings_row_hosts),
            subtitle = stringResource(R.string.settings_row_hosts_subtitle),
            onClick = onOpenHosts,
            trailing = { RpChevronEndIcon() },
        )
        SettingRow(
            title = stringResource(R.string.settings_row_accounts),
            subtitle = stringResource(R.string.settings_row_accounts_subtitle),
            onClick = onOpenAccounts,
            trailing = { RpChevronEndIcon() },
        )

        // 3. Streaming
        SectionLabel(text = stringResource(R.string.settings_section_stream))
        // 摘要顯示的是「生效值」而不是持久化偏好：畫質被鎖時被免費層上限夾住的值
        // 才是實際會用到的（實機回饋 三-1；17 D10 起畫質免費，不會被夾）
        SettingRow(
            title = stringResource(R.string.settings_row_quality),
            subtitle = if (effective.capped) stringResource(R.string.quality_hint) else null,
            value = stringResource(
                R.string.quality_summary_format,
                stringResource(resolutionSummaryRes(effective.height)),
                effective.fps,
            ),
            onClick = onOpenQuality,
            trailing = { RpChevronEndIcon() },
        )
        SettingRow(
            title = stringResource(R.string.settings_row_scaling),
            subtitle = stringResource(R.string.settings_row_scaling_subtitle),
            value = stringResource(scalingNameRes(stream.scaling)),
            onClick = viewModel::cycleScaling,
        )
        SettingRow(
            title = stringResource(R.string.settings_row_mobile_data),
            subtitle = stringResource(R.string.settings_row_mobile_data_subtitle),
            onClick = { viewModel.setCellularAuto720p(!cellularAuto720p) },
            trailing = {
                Switch(
                    checked = cellularAuto720p,
                    onCheckedChange = viewModel::setCellularAuto720p,
                )
            },
        )
        // 子母畫面曾是 Pro 權益（01 §3），17 D10 起免費。收費且未購買時掛 PRO 標示，點下去走這一頁既有的
        // Pro 入口（同一個 settings 來源），不另開付費點；串流頁本身離開 app 時不會彈任何東西
        if (!pipLocked) {
            SettingRow(
                title = stringResource(R.string.settings_row_pip),
                subtitle = stringResource(R.string.settings_row_pip_subtitle),
                onClick = { viewModel.setPipOnLeave(!pipOnLeave) },
                trailing = {
                    Switch(checked = pipOnLeave, onCheckedChange = viewModel::setPipOnLeave)
                },
            )
        } else {
            SettingRow(
                title = stringResource(R.string.settings_row_pip),
                subtitle = stringResource(R.string.settings_row_pip_subtitle),
                onClick = { viewModel.openPaywall(onOpenPaywall) },
                trailing = { ProTag() },
            )
        }

        // 3a. 直播（docs/28 §4.3）：存下來的平台與金鑰（新增在開播精靈裡做，這裡只管改名、換金鑰、刪除），
        // 以及畫面設定（版面、鏡頭、浮水印：不用先開播就能調）
        SectionLabel(text = stringResource(R.string.settings_section_live))
        SettingRow(
            title = stringResource(R.string.settings_row_live_destinations),
            subtitle = stringResource(R.string.settings_row_live_destinations_subtitle),
            onClick = onOpenLiveDestinations,
            trailing = { RpChevronEndIcon() },
        )
        SettingRow(
            title = stringResource(R.string.settings_row_live_scene),
            subtitle = stringResource(R.string.settings_row_live_scene_subtitle),
            onClick = onOpenLiveScene,
            trailing = { RpChevronEndIcon() },
        )

        // 3b. AI 副駕駛（docs/23/06 §3.6）：Remote Config 關掉時整個分區不渲染
        if (viewModel.copilotRemoteEnabled) {
            SectionLabel(text = stringResource(R.string.copilot_section))
            SettingRow(
                title = stringResource(R.string.copilot_settings_row),
                subtitle = stringResource(R.string.copilot_settings_row_subtitle),
                onClick = onOpenCopilot,
                trailing = { RpChevronEndIcon() },
            )
        }

        // 4. Controller
        SectionLabel(text = stringResource(R.string.settings_section_pad))
        SettingRow(
            title = stringResource(R.string.settings_row_layouts),
            subtitle = stringResource(R.string.settings_row_layouts_subtitle),
            onClick = onOpenLayouts,
            trailing = { RpChevronEndIcon() },
        )
        SettingRow(
            title = stringResource(R.string.settings_row_gamepads),
            subtitle = stringResource(R.string.settings_row_gamepads_subtitle),
            onClick = onOpenGamepads,
            trailing = { RpChevronEndIcon() },
        )

        // 5. Network
        SectionLabel(text = stringResource(R.string.settings_section_network))
        SettingRow(
            title = stringResource(R.string.settings_row_doctor),
            subtitle = stringResource(R.string.settings_row_doctor_subtitle),
            onClick = onOpenDoctor,
            trailing = { RpChevronEndIcon() },
        )
        // 遠端連線已經生效（07 §9.2）：不再標「即將推出」，改為導到主機對應頁，
        // 讓使用者自己確認哪一台主機要對應到 PSN
        SettingRow(
            title = stringResource(R.string.settings_row_remote),
            subtitle = stringResource(R.string.settings_row_remote_subtitle),
            onClick = onOpenRemoteMatch,
        )
        // 緊跟在遠端連線之後：它改的就是那顆按鈕在家裡的行為。預設開，關掉才一律走 PSN
        SettingRow(
            title = stringResource(R.string.settings_row_remote_prefer_local),
            subtitle = stringResource(R.string.settings_row_remote_prefer_local_subtitle),
            onClick = { viewModel.setRemotePreferLocal(!remotePreferLocal) },
            trailing = {
                Switch(checked = remotePreferLocal, onCheckedChange = viewModel::setRemotePreferLocal)
            },
        )
        // 「我的路由器要怎麼設」是使用者會主動來找的問題，不該只能從跑完一次診斷才到得了
        SettingRow(
            title = stringResource(R.string.settings_row_port_forward),
            subtitle = stringResource(R.string.settings_row_port_forward_subtitle),
            onClick = onOpenPortForward,
            trailing = { RpChevronEndIcon() },
        )
        // 遠端連線失敗時 `stream_remote_fail_nat_symmetric` 會叫使用者「到設定裡打開埠猜測」，
        // 在 R3 之前這頁根本沒有這一列（10 §4 R3）。放在埠轉發之後：兩者都是「連不上時
        // 才需要動」的網路手段，埠轉發治本、埠猜測是繞過對稱式 NAT 的權宜之計。
        SettingRow(
            title = stringResource(R.string.settings_row_port_guessing),
            subtitle = stringResource(R.string.settings_row_port_guessing_subtitle),
            onClick = { viewModel.setPortGuessing(!portGuessing) },
            trailing = {
                Switch(checked = portGuessing, onCheckedChange = viewModel::setPortGuessing)
            },
        )
        // 大陸等連不上 PSN 的地區用：信令走手機上的代理 App，串流照樣直連。
        // 放在網路區最後：絕大多數人用預設的「自動」就好，不該擠在常用的列前面
        SettingRow(
            title = stringResource(R.string.settings_row_psn_proxy),
            subtitle = stringResource(R.string.settings_row_psn_proxy_subtitle),
            value = psnProxySummary(psnProxyMode, psnManualProxy),
            onClick = { psnProxyDialog = true },
        )
        if (psnProxyDialog) {
            val detect by viewModel.proxyDetect.collectAsStateWithLifecycle()
            val test by viewModel.proxyTest.collectAsStateWithLifecycle()
            val close = {
                psnProxyDialog = false
                viewModel.resetPsnProxyDialog()
            }
            PsnProxyDialog(
                initialMode = psnProxyMode,
                initialManual = psnManualProxy,
                detect = detect,
                test = test,
                onDetect = viewModel::detectLocalProxy,
                onDetectApplied = viewModel::markDetectedProxyApplied,
                onTest = viewModel::testPsnProxy,
                onFieldsChanged = viewModel::clearPsnProxyTest,
                onSave = { mode, manual ->
                    viewModel.savePsnProxy(mode, manual)
                    close()
                },
                onDismiss = close,
            )
        }

        // 6. Privacy
        SectionLabel(text = stringResource(R.string.settings_section_privacy))
        SettingRow(
            title = stringResource(R.string.settings_row_analytics),
            subtitle = stringResource(R.string.settings_row_analytics_subtitle),
            onClick = { viewModel.setAnalyticsEnabled(!analyticsEnabled) },
            trailing = {
                Switch(checked = analyticsEnabled, onCheckedChange = viewModel::setAnalyticsEnabled)
            },
        )
        SettingRow(
            title = stringResource(R.string.settings_row_privacy),
            subtitle = stringResource(R.string.settings_row_privacy_subtitle),
            onClick = onOpenPrivacy,
            trailing = { RpChevronEndIcon() },
        )

        // 7. Appearance
        SectionLabel(text = stringResource(R.string.settings_section_appearance))
        SettingRow(
            title = stringResource(R.string.settings_row_theme),
            // 偏好讀到之前不寫值，免得先閃一個不對的主題名
            value = theme?.let { stringResource(themeNameRes(it)) },
            onClick = onOpenAppearance,
            trailing = { RpChevronEndIcon() },
        )

        // 8. About（版本與開源授權在裡面）
        SectionLabel(text = stringResource(R.string.settings_section_about))
        SettingRow(
            title = stringResource(R.string.settings_row_about),
            value = BuildConfig.VERSION_NAME,
            onClick = onOpenAbout,
            trailing = { RpChevronEndIcon() },
        )

        // 9. Debug：只在 debug 包顯示，release 連分區都不建。
        if (BuildConfig.DEBUG) {
            SectionLabel(text = stringResource(R.string.settings_section_debug))

            // 本地區網直連（跳過 VPN）：打開時原生 UDP（探索、喚醒、本地串流）綁回 Wi-Fi／乙太網路。
            // 放在分區第一列是因為它跟模擬身份無關，付費下載版的 debug 包也可能要測。
            val debugLocalLanBypass by viewModel.debugLocalLanBypass.collectAsStateWithLifecycle()
            SettingRow(
                title = stringResource(R.string.settings_debug_lan_bypass),
                subtitle = stringResource(R.string.settings_debug_lan_bypass_subtitle),
                onClick = { viewModel.setDebugLocalLanBypass(!debugLocalLanBypass) },
                trailing = {
                    Switch(
                        checked = debugLocalLanBypass,
                        onCheckedChange = viewModel::setDebugLocalLanBypass,
                    )
                },
            )

            // 模擬身份（corekit README §3.3）。點一下開清單而不是循環切換：
            // 循環沒有「現在選了什麼、還有哪些可選」的回饋（七-1）。
            // 付費下載版不渲染（17 D2 補充判定）：權益恆為 true，切身分不會改變任何東西；
            // 要測免費路徑就把 relaypad.edition 改成 free 建 debug 包
            if (!viewModel.paidEdition) {
                val debugIdentity by viewModel.debugIdentity.collectAsStateWithLifecycle()
                var identityPicker by remember { mutableStateOf(false) }
                SettingRow(
                    title = stringResource(R.string.settings_debug_identity),
                    value = stringResource(debugIdentityNameRes(debugIdentity)),
                    onClick = { identityPicker = true },
                )
                if (identityPicker) {
                    RpDialog(
                        title = stringResource(R.string.settings_debug_identity),
                        text = "",
                        confirmText = stringResource(R.string.action_ok),
                        onConfirm = { identityPicker = false },
                        onDismissRequest = { identityPicker = false },
                        content = {
                            DEBUG_IDENTITIES.forEach { identity ->
                                SettingRow(
                                    title = stringResource(debugIdentityNameRes(identity)),
                                    value = if (identity == debugIdentity) {
                                        stringResource(R.string.settings_debug_identity_current)
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        viewModel.setDebugIdentity(identity)
                                        identityPicker = false
                                    },
                                )
                            }
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }
}

/** debug 清單裡列出的模擬身份，順序與 `ProManager.IDENTITY_*` 一致。 */
private val DEBUG_IDENTITIES = listOf(
    ProManager.IDENTITY_REAL,
    ProManager.IDENTITY_FREE,
    ProManager.IDENTITY_PRO,
    ProManager.IDENTITY_BILLING_UNAVAILABLE,
)

/** 模擬身份的顯示名，順序與 `ProManager.IDENTITY_*` 一致（0 到 3）。 */
private fun debugIdentityNameRes(identity: Int): Int = when (identity) {
    1 -> R.string.debug_identity_free
    2 -> R.string.debug_identity_pro
    3 -> R.string.debug_identity_billing_unavailable
    else -> R.string.debug_identity_real
}

internal fun themeNameRes(theme: UiTheme): Int = when (theme) {
    UiTheme.HUD -> R.string.theme_hud_name
    UiTheme.MECHA -> R.string.theme_mecha_name
    UiTheme.SUNSET -> R.string.theme_sunset_name
}

internal fun scalingNameRes(scaling: VideoScaling): Int = when (scaling) {
    VideoScaling.FIT -> R.string.quality_scaling_fit
    VideoScaling.STRETCH -> R.string.quality_scaling_stretch
    VideoScaling.CROP -> R.string.quality_scaling_crop
}

/** 設定頁摘要沿用畫質頁的解析度字串，避免兩處寫法不一致。 */
private fun resolutionSummaryRes(height: Int): Int = when {
    height >= 1080 -> R.string.quality_resolution_1080
    height >= 720 -> R.string.quality_resolution_720
    height >= 540 -> R.string.quality_resolution_540
    else -> R.string.quality_resolution_360
}
