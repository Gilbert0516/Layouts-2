package com.dylan.remotepad.core.ui.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.BigActionButton
import com.dylan.remotepad.core.ui.components.BigActionStyle
import com.dylan.remotepad.core.ui.components.DoctorRow
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.FreeTag
import com.dylan.remotepad.core.ui.components.HostCard
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.ProTag
import com.dylan.remotepad.core.ui.components.RpCheckState
import com.dylan.remotepad.core.ui.components.RpDialogSurface
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.StatTileData
import com.dylan.remotepad.core.ui.components.StatTileRow
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.components.StepIndicator
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.pad.DPad
import com.dylan.remotepad.core.ui.pad.FaceButton
import com.dylan.remotepad.core.ui.pad.PadDirection
import com.dylan.remotepad.core.ui.pad.PadSymbol
import com.dylan.remotepad.core.ui.pad.ShoulderButton
import com.dylan.remotepad.core.ui.pad.SmallButton
import com.dylan.remotepad.core.ui.pad.Stick
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 全元件一頁預覽（05 §11.3）。兩套主題各出一張，用來一眼比對 token 是否成套。
 */
@Preview(name = "Gallery", widthDp = 420, heightDp = 2200, showBackground = true)
@Composable
private fun PreviewGallery(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme, modifier = Modifier.verticalScroll(rememberScrollState())) {
        TopBar(title = "Remote pad", subtitle = "// Lobby")

        StepIndicator(currentStep = 3)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip(text = "Ready", status = RpStatus.READY)
            StatusChip(text = "Standby", status = RpStatus.IDLE)
            StatusChip(text = "Failed", status = RpStatus.FAILED)
        }

        HostCard(
            name = "Living room",
            address = "192.168.1.24",
            statusText = "Ready",
            status = RpStatus.READY,
            selected = true,
            unitLabel = "Unit 01",
            onClick = {},
            actions = {
                SecondaryButton(text = "Wake", onClick = {})
                SecondaryButton(text = "Sleep", onClick = {})
            },
        )

        BigActionButton(title = "Controller", subtitle = "Use this phone as a pad", onClick = {})
        BigActionButton(
            title = "Stream",
            subtitle = "Play on this screen",
            onClick = {},
            style = BigActionStyle.SECONDARY,
            trailing = { ProTag() },
        )

        StatTileRow(
            tiles = listOf(
                StatTileData("Ping", "18", "MS"),
                StatTileData("Bitrate", "12", "Mbps"),
                StatTileData("Frame", "60", "fps"),
            ),
            highlightedIndex = 0,
        )

        DoctorRow(
            index = 1,
            title = "Same network",
            description = "Phone and console share a subnet",
            state = RpCheckState.PASS,
        )
        DoctorRow(
            index = 2,
            title = "Port reachable",
            description = "UDP port is blocked by the router",
            state = RpCheckState.FAIL,
            footer = { SecondaryButton(text = "How to fix", onClick = {}) },
        )

        SectionLabel("Video")
        SettingRow(title = "Resolution", value = "1080p", onClick = {})
        SettingRow(title = "Haptics", subtitle = "Vibrate on button press", onClick = {})

        RpTextField(value = "192.168.1.24", onValueChange = {}, label = "Console address")

        RpSnackbar(text = "Console is waking up", actionText = "Retry", onAction = {})

        RpDialogSurface {
            Text(
                text = "Forget this console?",
                style = RemotePadTheme.type.titleSmall.localized(),
                color = RemotePadTheme.colors.text,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextActionButton(text = "Cancel", onClick = {})
                PrimaryButton(text = "Forget", onClick = {})
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProTag()
            FreeTag()
        }

        // 手柄鍵
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FaceButton(PadSymbol.PYRAMID, pressed = false)
            FaceButton(PadSymbol.MOON, pressed = false)
            FaceButton(PadSymbol.CROSS, pressed = true)
            FaceButton(PadSymbol.BOX, pressed = false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ShoulderButton(label = "L1", pressed = false)
            ShoulderButton(label = "R2", pressed = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Stick(offset = Offset.Zero, pressed = false)
            Stick(offset = Offset(0.6f, -0.4f), pressed = true)
            DPad(pressedDirections = setOf(PadDirection.LEFT))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton(label = "Share", pressed = false)
            SmallButton(label = "Options", pressed = true)
        }

        EmptyState(
            title = "No console found",
            description = "Make sure the console is on the same network.",
            actionText = "Search again",
            onAction = {},
        )
    }
}
