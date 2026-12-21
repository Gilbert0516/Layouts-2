package com.dylan.remotepad.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.R
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme

/**
 * 精靈步驟指示（05 §9）：五格條。
 * Hud 為 `small` 切角條、完成段 `primaryBright`；
 * Mecha 為直角條、完成段 `primary`，目前段再加 `accent`。
 *
 * @param currentStep 從 1 起算。
 */
@Composable
fun StepIndicator(
    currentStep: Int,
    modifier: Modifier = Modifier,
    totalSteps: Int = 5,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val description = stringResource(R.string.rp_step_of, currentStep, totalSteps)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(totalSteps) { i ->
            val step = i + 1
            val target = when {
                colors.hasAccent && step == currentStep -> colors.accent
                step <= currentStep -> if (colors.hasAccent) colors.primary else colors.primaryBright
                else -> colors.outline
            }
            val fill by animateColorAsState(
                target,
                tween(motion.stepMillis, easing = motion.standardEasing),
                label = "stepFill",
            )
            Box(
                Modifier
                    .weight(1f)
                    .height(4.dp)
                    .background(fill, shapes.small)
            )
        }
    }
}

@Preview(name = "StepIndicator", showBackground = true)
@Composable
private fun StepIndicatorPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        StepIndicator(currentStep = 1)
        StepIndicator(currentStep = 3)
        StepIndicator(currentStep = 5)
    }
}
