package io.github.nuke.oss.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun NukeSliderRow(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    subtitle: String? = null,
    steps: Int = 0,
    onChange: (Float) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(
            title,
            style = TextStyle(
                color = NukeTheme.colors.textPrimary,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        )
        if (subtitle != null) {
            BasicText(subtitle, style = TextStyle(color = NukeTheme.colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            NukeSlider(
                value = value,
                onValueChange = onChange,
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = title
                    stateDescription = valueText
                },
                valueRange = range,
                steps = steps,
            )
            Spacer(Modifier.width(10.dp))
            BasicText(
                valueText,
                Modifier.widthIn(min = 42.dp).clearAndSetSemantics {},
                style = TextStyle(
                    color = NukeTheme.colors.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.End,
                ),
            )
        }
    }
}

// Nuke-styled Material 3 slider.
// The pointer observer only observes the gesture in the Initial pass. It deliberately does not
// consume the event, so Material 3 remains the owner of value calculation and the first tap keeps
// its actual position instead of being interpreted as the range start.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NukeSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    activeTrackColor: Color = NukeTheme.colors.accent,
    inactiveTrackColor: Color = NukeTheme.colors.border,
    thumbColor: Color = NukeTheme.colors.sliderThumb,
    thumbSize: Dp = 20.dp,
    trackHeight: Dp = 6.dp,
    hapticEnabled: Boolean? = null,
    hapticFeedbackType: HapticFeedbackType = HapticFeedbackType.ContextClick,
) {
    val interactionSource = remember { MutableInteractionSource() }
    var isPressed by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val resolvedHapticEnabled = hapticEnabled ?: NukeTheme.clickHapticEnabled
    val thumbScale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(),
        label = "NukeSliderThumbScale",
    )
    val safeRange = valueRange.start..valueRange.endInclusive
    val safeValue = value.coerceIn(safeRange.start, safeRange.endInclusive)

    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        Slider(
            value = safeValue,
            onValueChange = onValueChange,
            modifier = modifier.pointerInput(enabled, hapticFeedbackType, resolvedHapticEnabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    isPressed = true
                    if (resolvedHapticEnabled) {
                        haptic.performHapticFeedback(hapticFeedbackType)
                    }
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        isPressed = false
                    }
                }
            },
            enabled = enabled,
            valueRange = safeRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            interactionSource = interactionSource,
            colors = SliderDefaults.colors(
                activeTrackColor = activeTrackColor,
                inactiveTrackColor = inactiveTrackColor,
                thumbColor = thumbColor,
                disabledActiveTrackColor = activeTrackColor.copy(alpha = 0.38f),
                disabledInactiveTrackColor = inactiveTrackColor.copy(alpha = 0.38f),
                disabledThumbColor = thumbColor.copy(alpha = 0.38f),
            ),
            thumb = {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(thumbSize)
                        .graphicsLayer {
                            scaleX = thumbScale
                            scaleY = thumbScale
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .size(thumbSize)
                            .clip(CircleShape)
                            .background(
                                if (enabled) thumbColor else thumbColor.copy(alpha = 0.38f),
                            ),
                    )
                }
            },
            track = { sliderState ->
                SliderDefaults.Track(
                    sliderState = sliderState,
                    enabled = enabled,
                    colors = SliderDefaults.colors(
                        activeTrackColor = activeTrackColor,
                        inactiveTrackColor = inactiveTrackColor,
                        disabledActiveTrackColor = activeTrackColor.copy(alpha = 0.38f),
                        disabledInactiveTrackColor = inactiveTrackColor.copy(alpha = 0.38f),
                    ),
                    drawStopIndicator = null,
                    // Dense step markers would obscure the track on narrow screens.
                    drawTick = { _, _ -> },
                    thumbTrackGapSize = 0.dp,
                    modifier = Modifier.height(trackHeight),
                )
            },
        )
    }
}
