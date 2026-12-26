// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.floating

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import com.akeyboard.AKeyboardApp
import com.akeyboard.R
import com.akeyboard.audio.AudioCaptureManager
import com.akeyboard.live.GeminiLiveClient
import com.akeyboard.live.VoiceDictationSession
import com.akeyboard.live.VoiceSessionPhase
import com.akeyboard.remote.RemoteDictationActivity
import com.akeyboard.settings.SettingsActivity
import com.akeyboard.ui.FloatingBubbleIcon
import com.akeyboard.ui.FloatingDismissTarget
import com.akeyboard.ui.FloatingPanelScreen
import com.akeyboard.util.canDrawOverlays
import com.akeyboard.util.copyTextToClipboard
import com.akeyboard.util.hasPermission
import com.akeyboard.util.isNetworkAvailable
import com.akeyboard.util.observeDefaultNetworkChanges
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class FloatingVoiceService : LifecycleService(), SavedStateRegistryOwner {

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    private lateinit var liveClient: GeminiLiveClient
    private lateinit var dictationSession: VoiceDictationSession
    private lateinit var controller: FloatingVoiceController
    private lateinit var overlayWindow: FloatingOverlayWindow

    private var foregroundStarted = false
    private var receiverRegistered = false
    private var preferBuiltInMic = true
    private var unregisterNetworkObserver: () -> Unit = {}

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                controller.collapse()
            }
        }
    }

    override fun onCreate() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        super.onCreate()

        val app = application as AKeyboardApp
        val initialSettings = runCatching {
            runBlocking { app.settingsRepository.settings.first() }
        }.getOrNull()
        preferBuiltInMic = initialSettings?.remotePreferBuiltInMic ?: true

        liveClient = GeminiLiveClient(
            okHttpClient = app.okHttpClient,
            onUsageReported = app::recordUsage
        )

        lateinit var controllerRef: FloatingVoiceController
        dictationSession = VoiceDictationSession(
            scope = lifecycleScope,
            audioManager = AudioCaptureManager(
                context = app,
                preferBuiltInMicProvider = { preferBuiltInMic }
            ),
            liveClient = liveClient,
            apiKeyStore = app.apiKeyStore,
            settingsRepository = app.settingsRepository,
            hasMicPermission = { hasPermission(Manifest.permission.RECORD_AUDIO) },
            isNetworkAvailable = { isNetworkAvailable() },
            onPhaseChanged = { phase -> controllerRef.onSessionPhaseChanged(phase) },
            onInterim = { text -> controllerRef.onSessionInterim(text) },
            onFinal = { text -> controllerRef.onSessionFinal(text) },
            onFinishComposing = { controllerRef.onSessionFinishComposing() },
            onError = { err -> controllerRef.onSessionError(err) }
        )

        val sessionPort = object : FloatingVoiceSessionPort {
            override fun warmUp() = dictationSession.warmUp()
            override fun onMicPressed() = dictationSession.onMicPressed()
            override fun onMicReleased() = dictationSession.onMicReleased()
            override fun abort() = dictationSession.abort()
            override fun resetPhaseToIdle() = dictationSession.resetPhaseToIdle()
            override fun closeLiveClient() = liveClient.close()
        }

        controller = FloatingVoiceController(
            sessionPort = sessionPort,
            copyToClipboard = { text -> copyTextToClipboard(CLIPBOARD_LABEL, text) },
            onClipboardCopied = {
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                    Toast.makeText(this, R.string.floating_copied_status, Toast.LENGTH_SHORT).show()
                }
            }
        )
        controller.setTapToTalkEnabled(initialSettings?.tapToTalkEnabled ?: false)
        controllerRef = controller

        overlayWindow = FloatingOverlayWindow(
            context = this,
            lifecycleOwner = this,
            savedStateRegistryOwner = this,
            bubbleContent = {
                FloatingBubbleIcon()
            },
            panelContent = {
                FloatingPanelScreen(
                    uiStateFlow = controller.uiState,
                    onMicPress = controller::onMicPressed,
                    onMicRelease = controller::onMicReleased,
                    onCopyRecent = controller::copyRecent,
                    onClearRecent = controller::clearRecent,
                    onOpenPcRemote = ::openPcRemote,
                    onOpenSettings = ::openSettings,
                    onCollapse = controller::collapse,
                    onToggleTapToTalk = {
                        val next = !controller.uiState.value.tapToTalkEnabled
                        controller.setTapToTalkEnabled(next)
                        lifecycleScope.launch {
                            app.settingsRepository.setTapToTalkEnabled(next)
                        }
                    }
                )
            },
            dismissContent = { armedFlow ->
                FloatingDismissTarget(isArmedFlow = armedFlow)
            },
            onBubbleClick = controller::expand,
            onBubbleDismiss = ::stopServiceGracefully,
            onOutsideTouch = {
                val state = controller.uiState.value
                val busy = state.phase == VoiceSessionPhase.RECORDING ||
                    state.phase == VoiceSessionPhase.FINALIZING
                if (!busy && state.error == null) {
                    controller.collapse()
                }
            },
            initialBubbleOnRight = initialSettings?.floatingBubbleOnRight ?: true,
            initialBubbleYFraction = initialSettings?.floatingBubbleYFraction
                ?: com.akeyboard.data.SettingsRepository.DEFAULT_BUBBLE_Y_FRACTION,
            onBubblePositionSaved = { onRight, yFraction ->
                lifecycleScope.launch {
                    app.settingsRepository.setFloatingBubblePosition(onRight, yFraction)
                }
            },
            onAttachFailed = ::stopServiceGracefully
        )

        lifecycleScope.launch {
            app.settingsRepository.settings.collect { settings ->
                preferBuiltInMic = settings.remotePreferBuiltInMic
                controller.setTapToTalkEnabled(settings.tapToTalkEnabled)
            }
        }

        unregisterNetworkObserver = observeDefaultNetworkChanges {
            if (controller.uiState.value.isExpanded) {
                dictationSession.onNetworkChanged()
            }
        }

        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true

        lifecycleScope.launch {
            controller.uiState.collect { state ->
                if (_isRunning.value) {
                    overlayWindow.render(state)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopServiceGracefully()
                return START_NOT_STICKY
            }
            ACTION_COLLAPSE -> {
                controller.collapse()
                return START_NOT_STICKY
            }
            else -> {
                if (!ensureForeground()) {
                    stopServiceGracefully()
                    return START_NOT_STICKY
                }
                if (!canDrawOverlays() || !hasPermission(Manifest.permission.RECORD_AUDIO)) {
                    stopServiceGracefully()
                    return START_NOT_STICKY
                }
                _isRunning.value = true
                overlayWindow.render(controller.uiState.value)
                return START_NOT_STICKY
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlayWindow.onConfigurationChanged()
    }

    override fun onDestroy() {
        _isRunning.value = false
        unregisterNetworkObserver()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            receiverRegistered = false
        }
        overlayWindow.destroy()
        dictationSession.close()
        super.onDestroy()
    }

    private fun ensureForeground(): Boolean {
        if (foregroundStarted) return true
        return try {
            ensureNotificationChannel()
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            foregroundStarted = true
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun stopServiceGracefully() {
        _isRunning.value = false
        controller.collapse()
        overlayWindow.destroy()
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.floating_notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openSettingsIntent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_SETTINGS,
            openSettingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, FloatingVoiceService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_STOP_SERVICE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.floating_notif_title))
            .setContentText(getString(R.string.floating_notif_text))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, getString(R.string.floating_notif_stop), stopPendingIntent)
            .build()
    }

    private fun openSettings() {
        controller.collapse()
        launchActivitySafely(Intent(this, SettingsActivity::class.java))
    }

    private fun openPcRemote() {
        controller.collapse()
        launchActivitySafely(Intent(this, RemoteDictationActivity::class.java))
    }

    private fun launchActivitySafely(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.floating_open_activity_failed, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val ACTION_START = "com.akeyboard.floating.ACTION_START"
        const val ACTION_STOP = "com.akeyboard.floating.ACTION_STOP"
        const val ACTION_COLLAPSE = "com.akeyboard.floating.ACTION_COLLAPSE"
        const val NOTIFICATION_CHANNEL_ID = "floating_voice_service"
        const val NOTIFICATION_ID = 1001
        private const val CLIPBOARD_LABEL = "AKeyboard Voice"
        private const val REQ_OPEN_SETTINGS = 1
        private const val REQ_STOP_SERVICE = 2

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context): Boolean {
            if (!context.canDrawOverlays() || !context.hasPermission(Manifest.permission.RECORD_AUDIO)) {
                return false
            }
            val intent = Intent(context, FloatingVoiceService::class.java).apply {
                action = ACTION_START
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalStateException) {
                false
            }
        }

        fun stop(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context, FloatingVoiceService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun collapse(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context, FloatingVoiceService::class.java).apply {
                action = ACTION_COLLAPSE
            }
            runCatching { context.startService(intent) }
        }
    }
}
