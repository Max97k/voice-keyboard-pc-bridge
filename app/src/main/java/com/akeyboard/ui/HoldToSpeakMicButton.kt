// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.akeyboard.R

@Composable
fun HoldToSpeakMicButton(
    isRecording: Boolean,
    isFinalizing: Boolean,
    contentDescriptionText: String,
    testTagName: String,
    onMicPress: () -> Unit,
    onMicRelease: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tapToToggle: Boolean = false,
    buttonSize: Dp = 84.dp,
    iconSize: Dp = 34.dp,
    onHoldChanged: (Boolean) -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    val micBg = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant
        isRecording -> MaterialTheme.colorScheme.error
        isFinalizing -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.primary
    }
    val micFg = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        isRecording -> MaterialTheme.colorScheme.onError
        isFinalizing -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onPrimary
    }
    val pressScale by animateFloatAsState(
        targetValue = if (isRecording) 1.08f else 1.0f,
        animationSpec = tween(durationMillis = 120),
        label = "micScale"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
    ) {
        if (isRecording) {
            val pulseTransition = rememberInfiniteTransition(label = "micPulse")
            val pulseScale by pulseTransition.animateFloat(
                initialValue = 1.0f,
                targetValue = 1.42f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 900),
                    repeatMode = RepeatMode.Restart
                ),
                label = "pulseScale"
            )
            val pulseAlpha by pulseTransition.animateFloat(
                initialValue = 0.35f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 900),
                    repeatMode = RepeatMode.Restart
                ),
                label = "pulseAlpha"
            )
            Box(
                modifier = Modifier
                    .size(buttonSize)
                    .scale(pulseScale)
                    .alpha(pulseAlpha)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error)
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(buttonSize)
                .scale(pressScale)
                .clip(CircleShape)
                .background(micBg)
                .testTag(testTagName)
                .semantics { contentDescription = contentDescriptionText }
                .pointerInput(enabled, isFinalizing, tapToToggle, isRecording) {
                    if (!enabled || isFinalizing) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        onHoldChanged(true)
                        try {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (!tapToToggle) {
                                onMicPress()
                            }
                            // Track the initial finger until release/cancel instead of aborting on minor bounds drift.
                            while (true) {
                                val event = awaitPointerEvent()
                                val pointer = event.changes.firstOrNull { it.id == down.id }
                                if (pointer == null || !pointer.pressed) break
                            }
                            if (tapToToggle) {
                                if (isRecording) onMicRelease() else onMicPress()
                            } else {
                                onMicRelease()
                            }
                        } finally {
                            onHoldChanged(false)
                        }
                    }
                }
        ) {
            if (isFinalizing) {
                CircularProgressIndicator(
                    color = micFg,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(32.dp)
                )
            } else if (tapToToggle && isRecording) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(micFg)
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_mic),
                    contentDescription = null,
                    tint = micFg,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}
