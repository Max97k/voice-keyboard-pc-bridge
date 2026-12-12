// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.akeyboard.R
import kotlinx.coroutines.flow.StateFlow

@Composable
fun FloatingBubbleIcon() {
    val cdBubble = stringResource(R.string.cd_floating_bubble)
    AKeyboardTheme {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shadowElevation = 6.dp,
            modifier = Modifier
                .padding(4.dp)
                .size(56.dp)
                .semantics {
                    testTagsAsResourceId = true
                    contentDescription = cdBubble
                }
                .testTag("floating_bubble_btn")
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_mic),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@Composable
fun FloatingDismissTarget(isArmedFlow: StateFlow<Boolean>) {
    val isArmed by isArmedFlow.collectAsState()
    val circleSize by animateDpAsState(
        targetValue = if (isArmed) 68.dp else 56.dp,
        label = "dismiss_size"
    )
    AKeyboardTheme {
        Box(
            modifier = Modifier
                .size(76.dp)
                .semantics { testTagsAsResourceId = true }
                .testTag("floating_dismiss_target"),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = CircleShape,
                color = if (isArmed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f)
                },
                contentColor = if (isArmed) {
                    MaterialTheme.colorScheme.onError
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                shadowElevation = 6.dp,
                modifier = Modifier.size(circleSize)
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = null,
                        modifier = Modifier.size(if (isArmed) 30.dp else 26.dp)
                    )
                }
            }
        }
    }
}
