package com.dylan.remotepad.feature.doctor.portforward

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.net.upnp.UpnpPortRole
import com.dylan.remotepad.core.net.upnp.UpnpPorts
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.doctor.R
import com.dylan.remotepad.feature.doctor.ui.BodyText
import com.dylan.remotepad.feature.doctor.ui.HintText

/**
 * UPnP 一鍵映射與手動埠轉發（07 §4.1、§4.2）。
 *
 * 一頁兩段：上面是「路由器支援 UPnP 就一鍵做完」，下面是「不支援就照這份清單自己設」。
 * 兩段共用 `UpnpPorts` 的清單，所以說明顯示的埠與實際映射的埠永遠一致。
 */
@Composable
fun PortForwardScreen(
    onBack: () -> Unit,
    viewModel: PortForwardViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.doctor_port_title),
            actions = {
                TextActionButton(
                    text = stringResource(R.string.doctor_port_back),
                    onClick = onBack,
                )
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            if (state.loading) {
                CircularProgressIndicator(color = colors.primary)
                return@Column
            }

            SectionLabel(text = stringResource(R.string.doctor_port_console_section))
            SettingRow(
                title = state.host?.nickname ?: stringResource(R.string.doctor_port_no_console),
                // 世代名稱不寫死字串（04 §5.6）：使用者可見文字不得出現主機型號
                subtitle = stringResource(
                    if (state.host?.isPs5 == true) {
                        R.string.doctor_port_generation_5
                    } else {
                        R.string.doctor_port_generation_4
                    },
                ),
            )
            RpTextField(
                value = state.ipv4,
                onValueChange = viewModel::onAddressChange,
                label = stringResource(R.string.doctor_port_address_label),
                placeholder = stringResource(R.string.doctor_port_address_hint),
                enabled = state.mapping != MappingState.BUSY,
            )
            if (!state.ipv4Valid) {
                HintText(text = stringResource(R.string.doctor_port_address_invalid))
            }

            SectionLabel(text = stringResource(R.string.doctor_port_upnp_section))
            if (state.upnpEnabled) {
                SettingRow(
                    title = stringResource(
                        when (state.gatewayAvailable) {
                            true -> R.string.doctor_port_gateway_found
                            false -> R.string.doctor_port_gateway_missing
                            null -> R.string.doctor_port_gateway_checking
                        },
                    ),
                    subtitle = state.probe?.wanAddress?.let {
                        stringResource(R.string.doctor_port_wan, it)
                    },
                )
            }

            if (!state.upnpEnabled) {
                // 遠端開關關掉時（04 §4.6、10 §2 P1-11）連閘道那一列都不顯示：那一列只會停在
                // 「檢查中…」誤導人。主按鈕留著但停用，讓使用者知道這條路存在、只是現在不能走
                PrimaryButton(
                    text = stringResource(R.string.doctor_port_map),
                    onClick = {},
                    enabled = false,
                )
                HintText(text = stringResource(R.string.doctor_port_upnp_disabled))
            } else if (state.gatewayAvailable == true) {
                // 確定不在主機區網時停用（原因由 messageRes 那一列講）：映射會加到別人的路由器上
                PrimaryButton(
                    text = stringResource(
                        if (state.mapping == MappingState.MAPPED) {
                            R.string.doctor_port_renew
                        } else {
                            R.string.doctor_port_map
                        },
                    ),
                    onClick = viewModel::mapNow,
                    enabled = state.mapping != MappingState.BUSY && state.sameLan != false,
                )
            }
            state.messageRes?.let { SettingRow(title = stringResource(it)) }
            // 只吃永久租期的路由器（10 §2 P1-3）：映射不會自己過期，得講清楚要回來手動移除
            if (state.permanentLease) {
                HintText(text = stringResource(R.string.doctor_port_permanent_lease))
            }

            state.entries.forEach { entry ->
                SettingRow(
                    title = "${entry.mapping.protocol.nativeValue} ${entry.mapping.port}",
                    subtitle = stringResource(entry.mapping.role.labelRes()),
                    value = stringResource(
                        if (entry.ok) {
                            R.string.doctor_port_entry_ok
                        } else {
                            R.string.doctor_port_entry_failed
                        },
                    ),
                )
            }
            // 「有紀錄或這次剛映射過」就顯示（10 §2 P1-4）：只看本次 entries 會讓重開 app 的
            // 使用者再也找不到這顆按鈕，路由器上那組洞就永遠留著了
            if (state.showRemove) {
                SecondaryButton(
                    text = stringResource(R.string.doctor_port_remove),
                    onClick = viewModel::unmapAll,
                    // 撤銷一樣是對手機現在這個網路的路由器下指令，不在主機區網時同樣停用
                    enabled = state.mapping != MappingState.BUSY && state.sameLan != false,
                )
            }

            SectionLabel(text = stringResource(R.string.doctor_port_manual_section))
            BodyText(text = stringResource(R.string.doctor_port_manual_steps))
            state.ports.forEach { mapping ->
                SettingRow(
                    title = "${mapping.protocol.nativeValue} ${mapping.port}",
                    subtitle = stringResource(mapping.role.labelRes()),
                )
            }
            SecondaryButton(
                text = stringResource(R.string.doctor_port_copy),
                onClick = { clipboard.setText(AnnotatedString(state.summary)) },
            )
            HintText(text = stringResource(R.string.doctor_port_router_hint))
            UpnpPorts.CommonRouterUrls.forEach { url ->
                SettingRow(title = url)
            }
            HintText(
                text = stringResource(R.string.doctor_port_security_note),
                modifier = Modifier.padding(top = RemotePadDimens.labelGap),
            )
            TextActionButton(
                text = stringResource(R.string.doctor_port_back),
                onClick = onBack,
            )
        }
    }
}

/**
 * 每條埠的用途文字（04 §5.6：畫面上的字一律走資源，10 §3 P2-5）。
 *
 * `PortMapping.label` 是寫進 UPnP 映射 description 的英文字（Wake／Control／Data），
 * 路由器後台顯示的就是它，所以那個欄位必須維持英文、不能在地化；畫面上要給使用者看的
 * 是這裡的譯文。兩者分開之後，中文使用者看到「喚醒」，路由器後台仍然是 "Wake"。
 */
@StringRes
private fun UpnpPortRole.labelRes(): Int = when (this) {
    UpnpPortRole.WAKE -> R.string.doctor_port_role_wake
    UpnpPortRole.CONTROL -> R.string.doctor_port_role_control
    UpnpPortRole.DATA -> R.string.doctor_port_role_data
}
