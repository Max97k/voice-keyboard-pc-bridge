// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.floating

import com.akeyboard.live.VoiceSessionError
import com.akeyboard.live.VoiceSessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingVoiceControllerTest {

    private class FakeSessionPort : FloatingVoiceSessionPort {
        var warmUpCalls = 0
        var micPressCalls = 0
        var micReleaseCalls = 0
        var abortCalls = 0
        var resetIdleCalls = 0
        var closeLiveCalls = 0

        override fun warmUp() {
            warmUpCalls++
        }

        override fun onMicPressed() {
            micPressCalls++
        }

        override fun onMicReleased() {
            micReleaseCalls++
        }

        override fun abort() {
            abortCalls++
        }

        override fun resetPhaseToIdle() {
            resetIdleCalls++
        }

        override fun closeLiveClient() {
            closeLiveCalls++
        }
    }

    @Test
    fun `expand warms up and collapse aborts and closes live client`() {
        val port = FakeSessionPort()
        val controller = FloatingVoiceController(
            sessionPort = port,
            copyToClipboard = { true }
        )

        assertFalse(controller.uiState.value.isExpanded)
        controller.expand()
        assertTrue(controller.uiState.value.isExpanded)
        assertEquals(1, port.resetIdleCalls)
        assertEquals(1, port.warmUpCalls)

        controller.onSessionPhaseChanged(VoiceSessionPhase.RECORDING)
        assertTrue(controller.uiState.value.keepScreenOn)
        controller.onSessionInterim("測試中")
        assertEquals("測試中", controller.uiState.value.interimText)

        controller.collapse()
        val collapsed = controller.uiState.value
        assertFalse(collapsed.isExpanded)
        assertEquals(VoiceSessionPhase.IDLE, collapsed.phase)
        assertEquals("", collapsed.interimText)
        assertFalse(collapsed.keepScreenOn)
        assertEquals(1, port.abortCalls)
        assertEquals(1, port.closeLiveCalls)
    }

    @Test
    fun `onSessionFinal copies to clipboard, caps history at 3, and auto-collapses on success`() {
        val port = FakeSessionPort()
        val copied = mutableListOf<String>()
        var toastCount = 0
        val controller = FloatingVoiceController(
            sessionPort = port,
            copyToClipboard = { text ->
                copied += text
                true
            },
            onClipboardCopied = { toastCount++ }
        )

        listOf("第一句\n", "第二句", "第三句", "第四句").forEach { phrase ->
            controller.expand()
            controller.onSessionFinal(phrase)
            assertFalse(controller.uiState.value.isExpanded)
        }

        assertEquals(listOf("第一句", "第二句", "第三句", "第四句"), copied)
        assertEquals(4, toastCount)
        assertEquals(
            listOf("第四句", "第三句", "第二句"),
            controller.uiState.value.recentTranscripts.map { it.text }
        )
    }

    @Test
    fun `clipboard failure keeps panel expanded, retains history, and exposes ClipboardFailed`() {
        val port = FakeSessionPort()
        var allowClipboard = false
        val controller = FloatingVoiceController(
            sessionPort = port,
            copyToClipboard = { allowClipboard }
        )

        controller.expand()
        controller.onSessionInterim("草稿")
        controller.onSessionFinal("重要訊息")

        val failedState = controller.uiState.value
        assertTrue(failedState.isExpanded)
        assertEquals("", failedState.interimText)
        assertFalse(failedState.copiedNoticeVisible)
        assertEquals(FloatingError.ClipboardFailed, failedState.error)
        assertEquals(listOf("重要訊息"), failedState.recentTranscripts.map { it.text })

        allowClipboard = true
        controller.copyRecent(failedState.recentTranscripts.first())
        val retried = controller.uiState.value
        assertTrue(retried.isExpanded)
        assertTrue(retried.copiedNoticeVisible)
        assertNull(retried.error)

        controller.clearRecent()
        assertTrue(controller.uiState.value.recentTranscripts.isEmpty())
        assertFalse(controller.uiState.value.copiedNoticeVisible)
    }

    @Test
    fun `onSessionError clears interim and onMicPressed clears previous error`() {
        val port = FakeSessionPort()
        val controller = FloatingVoiceController(
            sessionPort = port,
            copyToClipboard = { true }
        )

        controller.expand()
        controller.onSessionInterim("部分文字")
        controller.onSessionError(VoiceSessionError.NO_NETWORK)

        assertEquals("", controller.uiState.value.interimText)
        assertEquals(FloatingError.Session(VoiceSessionError.NO_NETWORK), controller.uiState.value.error)

        controller.onMicPressed()
        assertNull(controller.uiState.value.error)
        assertEquals(1, port.micPressCalls)
    }
}
