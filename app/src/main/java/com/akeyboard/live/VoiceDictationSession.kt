// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.live

import com.akeyboard.audio.AudioCaptureManager
import com.akeyboard.audio.AudioCaptureResult
import com.akeyboard.audio.AudioFailureReason
import com.akeyboard.data.ApiKeyStore
import com.akeyboard.data.SettingsRepository
import com.akeyboard.util.DiagnosticLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class VoiceSessionPhase {
    IDLE,
    WARM,
    RECORDING,
    FINALIZING
}

enum class VoiceSessionError {
    NO_PERMISSION,
    NO_KEY,
    NO_NETWORK,
    MIC_BUSY,
    INVALID_KEY,
    QUOTA_EXCEEDED,
    REGION_NOT_SUPPORTED,
    MAX_DURATION,
    GENERIC
}

class VoiceDictationSession(
    private val scope: CoroutineScope,
    private val audioManager: AudioCaptureManager,
    private val liveClient: GeminiLiveClient,
    private val apiKeyStore: ApiKeyStore,
    private val settingsRepository: SettingsRepository,
    private val hasMicPermission: () -> Boolean,
    private val isNetworkAvailable: () -> Boolean,
    private val onPhaseChanged: (VoiceSessionPhase) -> Unit,
    private val onInterim: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onFinishComposing: () -> Unit,
    private val onError: (VoiceSessionError) -> Unit,
    private val loadApiKey: suspend () -> String? = { apiKeyStore.load() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private var phase = VoiceSessionPhase.IDLE
    private var warmUpJob: Job? = null
    private var startJob: Job? = null
    private var liveEventsJob: Job? = null
    private var maxDurationJob: Job? = null
    private var finalizeJob: Job? = null
    private val runningComposingText = StringBuilder()
    private var hasCommittedCurrentTurn = false
    @Volatile
    private var micRequestedActive = false
    @Volatile
    private var finalizeDeadlineMs = 0L
    @Volatile
    private var finalizeMaxDeadlineMs = 0L

    init {
        audioManager.onCaptureError = { reason ->
            scope.launch {
                handleCaptureError(reason)
            }
        }
        observeLiveEvents()
    }

    fun warmUp() {
        warmUpJob?.cancel()
        warmUpJob = scope.launch {
            val key = loadApiKey()
            val settings = settingsRepository.settings.first()
            if (!key.isNullOrBlank() && hasMicPermission() && isNetworkAvailable()) {
                liveClient.warmUp(
                    scope = scope,
                    apiKey = key,
                    modelId = settings.selectedModelId,
                    languageCodes = settings.languageCodes,
                    smartMode = settings.smartModeEnabled
                )
            }
        }
    }

    fun onMicPressed() {
        if (phase == VoiceSessionPhase.FINALIZING || phase == VoiceSessionPhase.RECORDING || startJob?.isActive == true) return
        if (!hasMicPermission()) {
            onError(VoiceSessionError.NO_PERMISSION)
            return
        }
        if (!isNetworkAvailable()) {
            onError(VoiceSessionError.NO_NETWORK)
            return
        }

        micRequestedActive = true
        var launched: Job? = null
        launched = scope.launch {
            try {
                val key = withContext(ioDispatcher) { loadApiKey() }
                if (key.isNullOrBlank()) {
                    micRequestedActive = false
                    onError(VoiceSessionError.NO_KEY)
                    return@launch
                }
                if (!micRequestedActive) return@launch
                val settings = settingsRepository.settings.first()
                if (!micRequestedActive) return@launch
                when (val capture = withContext(ioDispatcher) { audioManager.start(scope) }) {
                    is AudioCaptureResult.Failed -> {
                        micRequestedActive = false
                        onError(
                            when (capture.reason) {
                                AudioFailureReason.NO_PERMISSION -> VoiceSessionError.NO_PERMISSION
                                AudioFailureReason.MIC_UNAVAILABLE -> VoiceSessionError.MIC_BUSY
                            }
                        )
                    }
                    is AudioCaptureResult.Started -> {
                        if (!micRequestedActive) {
                            withContext(ioDispatcher) { audioManager.stop() }
                            return@launch
                        }
                        runningComposingText.clear()
                        hasCommittedCurrentTurn = false
                        setPhase(VoiceSessionPhase.RECORDING)
                        DiagnosticLog.record("Session", "start", "model=${settings.selectedModelId}")
                        liveClient.startUtterance(
                            scope = scope,
                            apiKey = key,
                            modelId = settings.selectedModelId,
                            audioFrames = capture.frames,
                            languageCodes = settings.languageCodes,
                            smartMode = settings.smartModeEnabled
                        )
                        maxDurationJob?.cancel()
                        maxDurationJob = scope.launch {
                            delay(MAX_HOLD_DURATION_MS)
                            if (phase == VoiceSessionPhase.RECORDING) {
                                stopAndFinalize(reachedCap = true)
                            }
                        }
                    }
                }
            } finally {
                if (startJob === launched) {
                    startJob = null
                }
            }
        }
        startJob = launched
    }

    fun onMicReleased() {
        micRequestedActive = false
        if (startJob?.isActive == true) {
            return
        }
        if (phase != VoiceSessionPhase.RECORDING) return
        stopAndFinalize(reachedCap = false)
    }

    fun onNetworkChanged() {
        if (phase == VoiceSessionPhase.IDLE || phase == VoiceSessionPhase.WARM) {
            liveClient.invalidateWarmConnection()
            if (phase != VoiceSessionPhase.IDLE) {
                setPhase(VoiceSessionPhase.IDLE)
            }
            if (isNetworkAvailable()) {
                warmUp()
            }
        }
    }

    fun abort() {
        micRequestedActive = false
        warmUpJob?.cancel()
        warmUpJob = null
        startJob?.cancel()
        startJob = null
        maxDurationJob?.cancel()
        finalizeJob?.cancel()
        audioManager.stop()
        if (!hasCommittedCurrentTurn && runningComposingText.isNotEmpty()) {
            onFinishComposing()
        }
        runningComposingText.clear()
        hasCommittedCurrentTurn = false
        if (phase != VoiceSessionPhase.IDLE) {
            setPhase(VoiceSessionPhase.IDLE)
        }
    }

    fun close() {
        audioManager.onCaptureError = null
        abort()
        liveEventsJob?.cancel()
        liveClient.close()
    }

    fun resetPhaseToIdle() {
        setPhase(VoiceSessionPhase.IDLE)
    }

    private fun handleCaptureError(reason: AudioFailureReason) {
        if (phase != VoiceSessionPhase.RECORDING) return
        maxDurationJob?.cancel()
        finalizeJob?.cancel()
        audioManager.stop()
        liveClient.close()
        if (!hasCommittedCurrentTurn && runningComposingText.isNotEmpty()) {
            onFinishComposing()
        }
        runningComposingText.clear()
        hasCommittedCurrentTurn = false
        setPhase(VoiceSessionPhase.IDLE)
        onError(
            when (reason) {
                AudioFailureReason.NO_PERMISSION -> VoiceSessionError.NO_PERMISSION
                AudioFailureReason.MIC_UNAVAILABLE -> VoiceSessionError.MIC_BUSY
            }
        )
    }

    private fun setPhase(newPhase: VoiceSessionPhase) {
        phase = newPhase
        onPhaseChanged(newPhase)
    }

    private fun observeLiveEvents() {
        liveEventsJob?.cancel()
        liveEventsJob = scope.launch {
            liveClient.events.collect { event ->
                when (event) {
                    LiveEvent.Ready -> {
                        if (phase == VoiceSessionPhase.IDLE) {
                            setPhase(VoiceSessionPhase.WARM)
                        }
                    }
                    is LiveEvent.Interim -> {
                        if (phase == VoiceSessionPhase.RECORDING || phase == VoiceSessionPhase.FINALIZING) {
                            val clean = sanitizeSingleLine(event.text)
                            if (clean.isNotEmpty()) {
                                runningComposingText.clear()
                                runningComposingText.append(clean)
                                if (phase == VoiceSessionPhase.FINALIZING) {
                                    finalizeDeadlineMs = minOf(
                                        finalizeMaxDeadlineMs,
                                        clockMs() + liveClient.finalizeTimeout()
                                    )
                                }
                                onInterim(clean)
                            }
                        }
                    }
                    is LiveEvent.Final -> {
                        if (phase == VoiceSessionPhase.RECORDING || phase == VoiceSessionPhase.FINALIZING) {
                            DiagnosticLog.record("Session", "final", "chars=${event.text.length} phase=$phase")
                            commitFinalText(event.text)
                            if (phase == VoiceSessionPhase.FINALIZING) {
                                finalizeJob?.cancel()
                                rotateWarmConnection()
                            }
                        }
                    }
                    LiveEvent.TurnComplete -> {
                        DiagnosticLog.record(
                            "Session",
                            "turn_complete",
                            "phase=$phase committed=$hasCommittedCurrentTurn"
                        )
                        if (phase == VoiceSessionPhase.FINALIZING) {
                            if (!hasCommittedCurrentTurn && runningComposingText.isNotEmpty()) {
                                commitFinalText(runningComposingText.toString())
                            }
                            finalizeJob?.cancel()
                            rotateWarmConnection()
                        }
                    }
                    is LiveEvent.Failed -> {
                        if (phase != VoiceSessionPhase.RECORDING &&
                            phase != VoiceSessionPhase.FINALIZING &&
                            event.error is LiveError.Network
                        ) {
                            DiagnosticLog.record("Session", "idle_ws_dropped")
                            if (phase != VoiceSessionPhase.IDLE) {
                                setPhase(VoiceSessionPhase.IDLE)
                            }
                            return@collect
                        }
                        audioManager.stop()
                        maxDurationJob?.cancel()
                        finalizeJob?.cancel()
                        if (!hasCommittedCurrentTurn && runningComposingText.isNotEmpty()) {
                            onFinishComposing()
                        }
                        runningComposingText.clear()
                        setPhase(VoiceSessionPhase.IDLE)
                        onError(
                            when (event.error) {
                                LiveError.InvalidKey -> VoiceSessionError.INVALID_KEY
                                LiveError.QuotaExceeded -> VoiceSessionError.QUOTA_EXCEEDED
                                LiveError.RegionNotSupported -> VoiceSessionError.REGION_NOT_SUPPORTED
                                is LiveError.Network -> VoiceSessionError.GENERIC
                            }
                        )
                    }
                }
            }
        }
    }

    private fun stopAndFinalize(reachedCap: Boolean) {
        maxDurationJob?.cancel()
        audioManager.stop()
        setPhase(VoiceSessionPhase.FINALIZING)
        DiagnosticLog.record("Session", "release", "reachedCap=$reachedCap")

        finalizeJob?.cancel()
        finalizeJob = scope.launch {
            val sentActivityEnd = liveClient.finishUtterance(scope)
            if (!sentActivityEnd) {
                if (phase == VoiceSessionPhase.FINALIZING) {
                    runningComposingText.clear()
                    onFinishComposing()
                    setPhase(VoiceSessionPhase.IDLE)
                }
                return@launch
            }
            val startMs = clockMs()
            finalizeDeadlineMs = startMs + liveClient.finalizeTimeout()
            finalizeMaxDeadlineMs = startMs + liveClient.finalizeMaxTimeout()
            while (phase == VoiceSessionPhase.FINALIZING) {
                val remainingMs = finalizeDeadlineMs - clockMs()
                if (remainingMs <= 0L) break
                delay(minOf(remainingMs, FINALIZE_POLL_STEP_MS))
            }
            if (phase == VoiceSessionPhase.FINALIZING) {
                DiagnosticLog.record(
                    "Session",
                    "finalize_timeout",
                    "reachedCap=$reachedCap committed=$hasCommittedCurrentTurn"
                )
                if (!hasCommittedCurrentTurn && runningComposingText.isNotEmpty()) {
                    commitFinalText(runningComposingText.toString())
                } else {
                    onFinishComposing()
                }
                if (reachedCap) {
                    liveClient.close()
                    setPhase(VoiceSessionPhase.IDLE)
                    onError(VoiceSessionError.MAX_DURATION)
                } else {
                    rotateWarmConnection()
                }
            }
        }
    }

    private fun rotateWarmConnection() {
        DiagnosticLog.record("Session", "rotate")
        liveClient.drainAndDetach()
        setPhase(VoiceSessionPhase.IDLE)
        warmUp()
    }

    private fun commitFinalText(text: String) {
        if (hasCommittedCurrentTurn) return
        hasCommittedCurrentTurn = true
        runningComposingText.clear()
        val clean = sanitizeSingleLine(text)
        if (clean.isNotEmpty()) {
            onFinal(clean)
        } else {
            onFinishComposing()
        }
    }

    companion object {
        private const val MAX_HOLD_DURATION_MS = 60_000L
        private const val FINALIZE_POLL_STEP_MS = 250L

        private fun isLineBreak(c: Char): Boolean =
            c == '\r' || c == '\n' || c == '\u000B' || c == '\u000C' ||
                c == '\u0085' || c == '\u2028' || c == '\u2029'

        internal fun sanitizeSingleLine(text: String): String {
            val len = text.length
            var firstBreak = -1
            for (idx in 0 until len) {
                if (isLineBreak(text[idx])) {
                    firstBreak = idx
                    break
                }
            }
            if (firstBreak < 0) return text

            val out = StringBuilder(len)
            var i = 0
            while (i < len) {
                val c = text[i]
                if (c == ' ' || c == '\t' || isLineBreak(c)) {
                    val start = i
                    var hasBreak = false
                    while (i < len) {
                        val ch = text[i]
                        if (isLineBreak(ch)) {
                            hasBreak = true
                            i++
                        } else if (ch == ' ' || ch == '\t') {
                            i++
                        } else {
                            break
                        }
                    }
                    if (!hasBreak) {
                        out.append(text, start, i)
                    } else if (out.isNotEmpty() && i < len) {
                        out.append(' ')
                    }
                } else {
                    val start = i
                    while (i < len) {
                        val ch = text[i]
                        if (ch == ' ' || ch == '\t' || isLineBreak(ch)) break
                        i++
                    }
                    out.append(text, start, i)
                }
            }
            return out.toString()
        }
    }
}
