// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.data

import com.akeyboard.live.VoiceDictationSession

data class RecentTranscriptItem(
    val id: Long,
    val text: String
)

const val MAX_RECENT_TRANSCRIPTS = 3

/** Prepends a single-line trimmed transcript and caps the in-memory history at [maxItems]. */
fun appendRecentTranscript(
    current: List<RecentTranscriptItem>,
    nextId: Long,
    text: String,
    maxItems: Int = MAX_RECENT_TRANSCRIPTS
): List<RecentTranscriptItem> {
    val sanitized = VoiceDictationSession.sanitizeSingleLine(text).trim()
    if (sanitized.isEmpty() || maxItems <= 0) return current
    return (listOf(RecentTranscriptItem(id = nextId, text = sanitized)) + current)
        .take(maxItems)
}
