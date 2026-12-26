// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import com.akeyboard.util.DiagnosticLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

sealed class AudioCaptureResult {
    data class Started(val frames: Channel<ByteArray>) : AudioCaptureResult()
    data class Failed(val reason: AudioFailureReason) : AudioCaptureResult()
}

enum class AudioFailureReason {
    NO_PERMISSION,
    MIC_UNAVAILABLE
}

open class AudioCaptureManager(
    private val context: Context? = null,
    private val preferBuiltInMic: Boolean = false,
    private val preferBuiltInMicProvider: () -> Boolean = { preferBuiltInMic }
) {
    var onCaptureError: ((AudioFailureReason) -> Unit)? = null

    private val stateLock = Any()
    private var audioRecord: AudioRecord? = null
    private var audioRecordReleased: AtomicBoolean? = null
    private var captureJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private val isStopping = AtomicBoolean(false)

    @SuppressLint("MissingPermission")
    open fun start(scope: CoroutineScope): AudioCaptureResult {
        stop()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            DiagnosticLog.record("Audio", "start_failed", "invalid_min_buf=$minBuf")
            return AudioCaptureResult.Failed(AudioFailureReason.MIC_UNAVAILABLE)
        }
        val bufferSize = maxOf(minBuf, FRAME_BYTES * 4)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (_: SecurityException) {
            DiagnosticLog.record("Audio", "start_failed", "security_exception")
            return AudioCaptureResult.Failed(AudioFailureReason.NO_PERMISSION)
        } catch (_: IllegalArgumentException) {
            DiagnosticLog.record("Audio", "start_failed", "illegal_arg")
            return AudioCaptureResult.Failed(AudioFailureReason.MIC_UNAVAILABLE)
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            DiagnosticLog.record("Audio", "start_failed", "uninitialized")
            recorder.release()
            return AudioCaptureResult.Failed(AudioFailureReason.MIC_UNAVAILABLE)
        }

        val audioMgr = context?.getSystemService(AudioManager::class.java)
        if (preferBuiltInMicProvider() && audioMgr != null) {
            val builtIn = audioMgr
                .getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtIn != null) {
                recorder.setPreferredDevice(builtIn)
            }
        }

        val activeFocusRequest = requestTransientAudioFocus(audioMgr)

        try {
            recorder.startRecording()
        } catch (_: IllegalStateException) {
            DiagnosticLog.record("Audio", "start_failed", "start_recording_failed")
            abandonAudioFocus(audioMgr, activeFocusRequest)
            recorder.release()
            return AudioCaptureResult.Failed(AudioFailureReason.MIC_UNAVAILABLE)
        } catch (_: SecurityException) {
            DiagnosticLog.record("Audio", "start_failed", "start_recording_security")
            abandonAudioFocus(audioMgr, activeFocusRequest)
            recorder.release()
            return AudioCaptureResult.Failed(AudioFailureReason.NO_PERMISSION)
        }

        val channel = Channel<ByteArray>(
            capacity = CHANNEL_CAPACITY_FRAMES,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val released = AtomicBoolean(false)

        synchronized(stateLock) {
            audioRecord = recorder
            audioRecordReleased = released
            focusRequest = activeFocusRequest
            isStopping.set(false)
            captureJob = scope.launch(Dispatchers.IO) {
                val readBuf = ByteArray(FRAME_BYTES)
                try {
                    while (isActive && !isStopping.get()) {
                        val read = recorder.read(readBuf, 0, FRAME_BYTES)
                        if (read > 0) {
                            channel.trySend(readBuf.copyOf(read))
                        } else if (read == AudioRecord.ERROR_INVALID_OPERATION ||
                            read == AudioRecord.ERROR_DEAD_OBJECT ||
                            read == AudioRecord.ERROR_BAD_VALUE
                        ) {
                            if (!isStopping.get()) {
                                DiagnosticLog.record("Audio", "read_error", "code=$read")
                                onCaptureError?.invoke(AudioFailureReason.MIC_UNAVAILABLE)
                            }
                            break
                        }
                    }
                } finally {
                    channel.close()
                    runCatching {
                        if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            recorder.stop()
                        }
                    }
                    releaseOnce(recorder, released)
                    val req = synchronized(stateLock) {
                        if (focusRequest === activeFocusRequest) {
                            focusRequest = null
                            activeFocusRequest
                        } else {
                            null
                        }
                    }
                    abandonAudioFocus(audioMgr, req)
                }
            }
        }
        return AudioCaptureResult.Started(channel)
    }

    open fun stop() {
        isStopping.set(true)
        val rec: AudioRecord?
        val rel: AtomicBoolean?
        val job: Job?
        val req: AudioFocusRequest?
        synchronized(stateLock) {
            rec = audioRecord
            rel = audioRecordReleased
            job = captureJob
            req = focusRequest
            audioRecord = null
            audioRecordReleased = null
            captureJob = null
            focusRequest = null
        }
        runCatching {
            if (rec != null && rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop()
            }
        }
        abandonAudioFocus(context?.getSystemService(AudioManager::class.java), req)
        job?.cancel()
        if (job == null && rec != null && rel != null) {
            releaseOnce(rec, rel)
        }
    }

    private fun requestTransientAudioFocus(audioMgr: AudioManager?): AudioFocusRequest? {
        if (audioMgr == null) return null
        return runCatching {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener {}
                .build()
            if (audioMgr.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) req else null
        }.getOrNull()
    }

    private fun abandonAudioFocus(audioMgr: AudioManager?, req: AudioFocusRequest?) {
        if (audioMgr == null || req == null) return
        runCatching { audioMgr.abandonAudioFocusRequest(req) }
    }

    private fun releaseOnce(rec: AudioRecord, released: AtomicBoolean) {
        if (released.compareAndSet(false, true)) {
            runCatching { rec.release() }
        }
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_BYTES = 1280 // 40ms @ 16kHz 16-bit mono
        const val CHANNEL_CAPACITY_FRAMES = 50 // 2.0s buffer
    }
}
