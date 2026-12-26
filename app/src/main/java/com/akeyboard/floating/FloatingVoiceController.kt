// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.floating

import com.akeyboard.data.RecentTranscriptItem
import com.akeyboard.data.appendRecentTranscript
import com.akeyboard.live.VoiceDictationSession
import com.akeyboard.live.VoiceSessionError
import com.akeyboard.live.VoiceSessionPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

interface FloatingVoiceSessionPort {
    fun warmUp()
    fun onMicPressed()
    fun onMicReleased()
    fun abort()
    fun resetPhaseToIdle()
    fun closeLiveClient()
}

class FloatingVoiceController(
    private val sessionPort: FloatingVoiceSessionPort,
    private val copyToClipboard: (String) -> Boolean,
    private val onClipboardCopied: () -> Unit = {}
) {
    private val _uiState = MutableStateFlow(FloatingUiState())
    val uiState: StateFlow<FloatingUiState> = _uiState.asStateFlow()

    private var nextRecentId = 1L

    fun expand() {
        if (_uiState.value.isExpanded) return
        _uiState.update {
            it.copy(
                isExpanded = true,
                copiedNoticeVisible = false,
                error = null
            )
        }
        sessionPort.resetPhaseToIdle()
        sessionPort.warmUp()
    }

    fun collapse() {
        sessionPort.abort()
        sessionPort.closeLiveClient()
        _uiState.update {
            it.copy(
                isExpanded = false,
                phase = VoiceSessionPhase.IDLE,
                interimText = "",
                copiedNoticeVisible = false,
                error = null
            )
        }
    }

    fun onMicPressed() {
        if (!_uiState.value.isExpanded) return
        _uiState.update {
            it.copy(
                copiedNoticeVisible = false,
                error = null
            )
        }
        sessionPort.onMicPressed()
    }

    fun onMicReleased() {
        sessionPort.onMicReleased()
    }

    fun copyRecent(item: RecentTranscriptItem) {
        if (!_uiState.value.isExpanded) return
        val clean = VoiceDictationSession.sanitizeSingleLine(item.text).trim()
        if (clean.isEmpty()) return
        if (copyToClipboard(clean)) {
            onClipboardCopied()
            _uiState.update {
                it.copy(
                    copiedNoticeVisible = true,
                    error = null
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    copiedNoticeVisible = false,
                    error = FloatingError.ClipboardFailed
                )
            }
        }
    }

    fun clearRecent() {
        _uiState.update {
            it.copy(
                recentTranscripts = emptyList(),
                copiedNoticeVisible = false
            )
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun setTapToTalkEnabled(enabled: Boolean) {
        _uiState.update { it.copy(tapToTalkEnabled = enabled) }
    }

    fun onSessionPhaseChanged(phase: VoiceSessionPhase) {
        _uiState.update { state ->
            if (!state.isExpanded) {
                state.copy(phase = VoiceSessionPhase.IDLE)
            } else {
                state.copy(phase = phase)
            }
        }
    }

    fun onSessionInterim(text: String) {
        if (!_uiState.value.isExpanded) return
        _uiState.update { it.copy(interimText = text) }
    }

    fun onSessionFinal(text: String) {
        if (!_uiState.value.isExpanded) return
        val clean = VoiceDictationSession.sanitizeSingleLine(text).trim()
        if (clean.isEmpty()) {
            _uiState.update { it.copy(interimText = "") }
            return
        }

        val updatedRecent = appendRecentTranscript(_uiState.value.recentTranscripts, nextRecentId, clean)
        if (updatedRecent !== _uiState.value.recentTranscripts) {
            nextRecentId += 1L
        }

        if (copyToClipboard(clean)) {
            _uiState.update {
                it.copy(
                    interimText = "",
                    recentTranscripts = updatedRecent,
                    copiedNoticeVisible = true,
                    error = null
                )
            }
            onClipboardCopied()
            collapse()
        } else {
            _uiState.update {
                it.copy(
                    interimText = "",
                    recentTranscripts = updatedRecent,
                    copiedNoticeVisible = false,
                    error = FloatingError.ClipboardFailed
                )
            }
        }
    }

    fun onSessionFinishComposing() {
        _uiState.update { it.copy(interimText = "") }
    }

    fun onSessionError(error: VoiceSessionError) {
        if (!_uiState.value.isExpanded) return
        _uiState.update {
            it.copy(
                interimText = "",
                copiedNoticeVisible = false,
                error = FloatingError.Session(error)
            )
        }
    }
}
