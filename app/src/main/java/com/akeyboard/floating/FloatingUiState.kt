// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.floating

import com.akeyboard.data.RecentTranscriptItem
import com.akeyboard.live.VoiceSessionError
import com.akeyboard.live.VoiceSessionPhase

sealed interface FloatingError {
    data class Session(val error: VoiceSessionError) : FloatingError
    data object ClipboardFailed : FloatingError
}

data class FloatingUiState(
    val isExpanded: Boolean = false,
    val phase: VoiceSessionPhase = VoiceSessionPhase.IDLE,
    val interimText: String = "",
    val recentTranscripts: List<RecentTranscriptItem> = emptyList(),
    val copiedNoticeVisible: Boolean = false,
    val error: FloatingError? = null,
    val tapToTalkEnabled: Boolean = false
) {
    val keepScreenOn: Boolean
        get() = isExpanded && (phase == VoiceSessionPhase.RECORDING || phase == VoiceSessionPhase.FINALIZING)
}
