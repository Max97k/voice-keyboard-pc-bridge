// Copyright 2026 Max97k
// All rights reserved.
package com.akeyboard.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.takeOrElse
import com.akeyboard.R
import com.akeyboard.data.RecentTranscriptItem
import com.akeyboard.floating.FloatingError
import com.akeyboard.floating.FloatingUiState
import com.akeyboard.live.VoiceSessionError
import com.akeyboard.live.VoiceSessionPhase
import kotlinx.coroutines.flow.StateFlow

@Composable
fun FloatingPanelScreen(
    uiStateFlow: StateFlow<FloatingUiState>,
    onMicPress: () -> Unit,
    onMicRelease: () -> Unit,
    onCopyRecent: (RecentTranscriptItem) -> Unit,
    onClearRecent: () -> Unit,
    onOpenPcRemote: () -> Unit,
    onOpenSettings: () -> Unit,
    onCollapse: () -> Unit,
    onToggleTapToTalk: () -> Unit = {}
) {
    val state by uiStateFlow.collectAsState()
    val safeInsets = WindowInsets.navigationBars
        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
        .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))

    AKeyboardTheme {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { testTagsAsResourceId = true }
                .testTag("floating_panel_root"),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(safeInsets)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FloatingStatusBar(
                        state = state,
                        onOpenPcRemote = onOpenPcRemote,
                        onOpenSettings = onOpenSettings,
                        onCollapse = onCollapse,
                        onToggleTapToTalk = onToggleTapToTalk
                    )

                    // Reserve a fixed 3-line preview box so interim text updates never resize the WRAP_CONTENT overlay window or shift the mic button.
                    val bodyMedium = MaterialTheme.typography.bodyMedium
                    val interimLineHeight = bodyMedium.lineHeight.takeOrElse { 20.sp }
                    val interimBoxHeight = with(LocalDensity.current) {
                        (interimLineHeight * 3).toDp()
                    } + 20.dp

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(interimBoxHeight)
                    ) {
                        Text(
                            text = state.interimText,
                            style = bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("floating_interim_text")
                        )
                    }

                    if (state.recentTranscripts.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.floating_recent_label),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = onClearRecent,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .height(28.dp)
                                        .testTag("floating_recent_clear_btn")
                                ) {
                                    Text(
                                        text = stringResource(R.string.floating_btn_clear),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                            state.recentTranscripts.forEachIndexed { index, item ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("floating_recent_item_$index")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = item.text,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        OutlinedButton(
                                            onClick = { onCopyRecent(item) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            modifier = Modifier
                                                .height(30.dp)
                                                .testTag("floating_recent_copy_btn_$index")
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_copy),
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = stringResource(R.string.floating_btn_copy),
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        HoldToSpeakMicButton(
                            isRecording = state.phase == VoiceSessionPhase.RECORDING,
                            isFinalizing = state.phase == VoiceSessionPhase.FINALIZING,
                            contentDescriptionText = stringResource(R.string.cd_mic_button),
                            testTagName = "floating_mic_btn",
                            onMicPress = onMicPress,
                            onMicRelease = onMicRelease,
                            tapToToggle = state.tapToTalkEnabled,
                            buttonSize = 76.dp,
                            iconSize = 32.dp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingStatusBar(
    state: FloatingUiState,
    onOpenPcRemote: () -> Unit,
    onOpenSettings: () -> Unit,
    onCollapse: () -> Unit,
    onToggleTapToTalk: () -> Unit
) {
    val activeError = state.error
    val statusText = when {
        activeError != null -> when (activeError) {
            FloatingError.ClipboardFailed -> stringResource(R.string.err_clipboard_failed)
            is FloatingError.Session -> when (activeError.error) {
                VoiceSessionError.NO_KEY -> stringResource(R.string.err_no_key)
                VoiceSessionError.INVALID_KEY -> stringResource(R.string.err_invalid_key)
                VoiceSessionError.NO_PERMISSION -> stringResource(R.string.err_no_permission)
                VoiceSessionError.NO_NETWORK -> stringResource(R.string.err_no_network)
                VoiceSessionError.QUOTA_EXCEEDED -> stringResource(R.string.err_quota)
                VoiceSessionError.REGION_NOT_SUPPORTED -> stringResource(R.string.err_region_not_supported)
                VoiceSessionError.MIC_BUSY -> stringResource(R.string.err_mic_busy)
                VoiceSessionError.MAX_DURATION -> stringResource(R.string.err_max_duration)
                VoiceSessionError.GENERIC -> stringResource(R.string.err_generic)
            }
        }
        state.phase == VoiceSessionPhase.RECORDING -> stringResource(
            if (state.tapToTalkEnabled) R.string.tap_to_stop else R.string.listening
        )
        state.phase == VoiceSessionPhase.FINALIZING -> stringResource(R.string.finalizing)
        state.copiedNoticeVisible -> stringResource(R.string.floating_copied_status)
        state.tapToTalkEnabled -> stringResource(R.string.tap_to_speak)
        else -> stringResource(R.string.hold_to_speak)
    }

    val isActionableError = (activeError as? FloatingError.Session)?.error in setOf(
        VoiceSessionError.NO_KEY,
        VoiceSessionError.INVALID_KEY,
        VoiceSessionError.NO_PERMISSION,
        VoiceSessionError.REGION_NOT_SUPPORTED
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelMedium,
            color = when {
                activeError != null -> MaterialTheme.colorScheme.error
                state.copiedNoticeVisible -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .testTag("floating_status_text")
                .then(
                    if (isActionableError) {
                        Modifier.clickable(onClick = onOpenSettings)
                    } else {
                        Modifier
                    }
                )
        )

        TextButton(
            onClick = onToggleTapToTalk,
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.textButtonColors(
                containerColor = if (state.tapToTalkEnabled) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    Color.Transparent
                },
                contentColor = if (state.tapToTalkEnabled) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            ),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier
                .height(32.dp)
                .testTag("floating_tap_mode_btn")
        ) {
            Text(
                text = stringResource(R.string.mic_mode_tap),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1
            )
        }

        IconButton(
            onClick = onOpenPcRemote,
            modifier = Modifier
                .size(36.dp)
                .testTag("floating_pc_remote_btn")
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_computer),
                contentDescription = stringResource(R.string.cd_floating_pc_remote),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }

        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .size(36.dp)
                .testTag("floating_settings_btn")
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_settings),
                contentDescription = stringResource(R.string.open_settings),
                tint = if (isActionableError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(18.dp)
            )
        }

        IconButton(
            onClick = onCollapse,
            modifier = Modifier
                .size(36.dp)
                .testTag("floating_collapse_btn")
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.cd_floating_collapse),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
