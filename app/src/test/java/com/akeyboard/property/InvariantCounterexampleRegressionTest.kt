// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.property

import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.akeyboard.audio.AudioCaptureManager
import com.akeyboard.audio.AudioCaptureResult
import com.akeyboard.bridge.BridgeTransport
import com.akeyboard.bridge.BluetoothBridgeClient
import com.akeyboard.bridge.ConnectionState
import com.akeyboard.data.ApiKeyStore
import com.akeyboard.data.ModelRegistryClient
import com.akeyboard.data.RecentTranscriptItem
import com.akeyboard.data.SettingsRepository
import com.akeyboard.data.UsageDelta
import com.akeyboard.floating.FloatingVoiceController
import com.akeyboard.floating.FloatingVoiceSessionPort
import com.akeyboard.live.GeminiLiveClient
import com.akeyboard.live.VoiceDictationSession
import com.akeyboard.live.VoiceSessionError
import com.akeyboard.live.VoiceSessionPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class InvariantCounterexampleRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.close() }
    }

    private fun createCountingAudioManager(startCalls: AtomicInteger): AudioCaptureManager {
        return object : AudioCaptureManager() {
            private var ch: Channel<ByteArray>? = null
            override fun start(scope: CoroutineScope): AudioCaptureResult {
                startCalls.incrementAndGet()
                ch = Channel<ByteArray>(capacity = 4)
                return AudioCaptureResult.Started(ch!!)
            }

            override fun stop() {
                ch?.close()
                ch = null
            }
        }
    }

    @Test
    fun `VoiceDictationSession double onMicPressed during suspended loadApiKey starts audio once`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(tempFolder.root, "double_press.preferences_pb")
        }
        val keyGate = CompletableDeferred<String?>()
        val keyEntered = CompletableDeferred<Unit>()
        val startCalls = AtomicInteger(0)
        val okHttp = OkHttpClient()
        val liveClient = GeminiLiveClient(
            okHttpClient = okHttp,
            baseWsUrl = server.url("/ws").toString().replace("http://", "ws://"),
            base64Encoder = { Base64.getEncoder().encodeToString(it) }
        )
        val phases = CopyOnWriteArrayList<VoiceSessionPhase>()
        val session = VoiceDictationSession(
            scope = scope,
            audioManager = createCountingAudioManager(startCalls),
            liveClient = liveClient,
            apiKeyStore = ApiKeyStore(dataStore),
            settingsRepository = SettingsRepository(dataStore),
            hasMicPermission = { true },
            isNetworkAvailable = { true },
            onPhaseChanged = { phases += it },
            onInterim = {},
            onFinal = {},
            onFinishComposing = {},
            onError = {},
            loadApiKey = {
                keyEntered.complete(Unit)
                keyGate.await()
            }
        )

        try {
            session.onMicPressed()
            withTimeout(2_000) { keyEntered.await() }
            session.onMicPressed()
            keyGate.complete("test-key")
            withTimeout(2_000) {
                while (!phases.contains(VoiceSessionPhase.RECORDING)) {
                    delay(10)
                }
            }
            assertEquals(1, startCalls.get())
        } finally {
            session.close()
            scope.cancel()
            okHttp.dispatcher.executorService.shutdown()
            okHttp.connectionPool.evictAll()
        }
    }

    @Test
    fun `VoiceDictationSession onMicReleased during suspended loadApiKey cancels start`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(tempFolder.root, "early_release.preferences_pb")
        }
        val keyGate = CompletableDeferred<String?>()
        val keyEntered = CompletableDeferred<Unit>()
        val startCalls = AtomicInteger(0)
        val okHttp = OkHttpClient()
        val liveClient = GeminiLiveClient(
            okHttpClient = okHttp,
            baseWsUrl = server.url("/ws").toString().replace("http://", "ws://"),
            base64Encoder = { Base64.getEncoder().encodeToString(it) }
        )
        val phases = CopyOnWriteArrayList<VoiceSessionPhase>()
        val session = VoiceDictationSession(
            scope = scope,
            audioManager = createCountingAudioManager(startCalls),
            liveClient = liveClient,
            apiKeyStore = ApiKeyStore(dataStore),
            settingsRepository = SettingsRepository(dataStore),
            hasMicPermission = { true },
            isNetworkAvailable = { true },
            onPhaseChanged = { phases += it },
            onInterim = {},
            onFinal = {},
            onFinishComposing = {},
            onError = {},
            loadApiKey = {
                keyEntered.complete(Unit)
                keyGate.await()
            }
        )

        try {
            session.onMicPressed()
            withTimeout(2_000) { keyEntered.await() }
            session.onMicReleased()
            keyGate.complete("test-key")
            delay(100)
            assertEquals(0, startCalls.get())
            assertFalse(phases.contains(VoiceSessionPhase.RECORDING))
        } finally {
            session.close()
            scope.cancel()
            okHttp.dispatcher.executorService.shutdown()
            okHttp.connectionPool.evictAll()
        }
    }

    @Test
    fun `VoiceDictationSession abort during suspended loadApiKey cancels start`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(tempFolder.root, "early_abort.preferences_pb")
        }
        val keyGate = CompletableDeferred<String?>()
        val keyEntered = CompletableDeferred<Unit>()
        val startCalls = AtomicInteger(0)
        val okHttp = OkHttpClient()
        val liveClient = GeminiLiveClient(
            okHttpClient = okHttp,
            baseWsUrl = server.url("/ws").toString().replace("http://", "ws://"),
            base64Encoder = { Base64.getEncoder().encodeToString(it) }
        )
        val session = VoiceDictationSession(
            scope = scope,
            audioManager = createCountingAudioManager(startCalls),
            liveClient = liveClient,
            apiKeyStore = ApiKeyStore(dataStore),
            settingsRepository = SettingsRepository(dataStore),
            hasMicPermission = { true },
            isNetworkAvailable = { true },
            onPhaseChanged = {},
            onInterim = {},
            onFinal = {},
            onFinishComposing = {},
            onError = {},
            loadApiKey = {
                keyEntered.complete(Unit)
                keyGate.await()
            }
        )

        try {
            session.onMicPressed()
            withTimeout(2_000) { keyEntered.await() }
            session.abort()
            keyGate.complete("test-key")
            delay(100)
            assertEquals(0, startCalls.get())
        } finally {
            session.close()
            scope.cancel()
            okHttp.dispatcher.executorService.shutdown()
            okHttp.connectionPool.evictAll()
        }
    }

    @Test
    fun `BluetoothBridgeClient cancelConnect after connect returns closes transport and stays Disconnected`() = runBlocking(Dispatchers.IO) {
        val client = BluetoothBridgeClient(
            context = ContextWrapper(null),
            ioDispatcher = Dispatchers.IO,
            ackTimeoutMs = 500L
        )
        val enteredInputStream = CountDownLatch(1)
        val proceedInputStream = CountDownLatch(1)
        val transportClosed = AtomicBoolean(false)

        val racingTransport = object : BridgeTransport {
            override val inputStream: InputStream
                get() {
                    enteredInputStream.countDown()
                    proceedInputStream.await(2, TimeUnit.SECONDS)
                    return ByteArrayInputStream(ByteArray(0))
                }
            override val outputStream: OutputStream = ByteArrayOutputStream()
            override val isConnected: Boolean get() = !transportClosed.get()
            override fun connect() = Unit
            override fun close() {
                transportClosed.set(true)
            }
        }

        val connectDeferred = async(Dispatchers.IO) {
            client.connectTransport("Office-PC") { racingTransport }
        }
        assertTrue(enteredInputStream.await(2, TimeUnit.SECONDS))
        client.cancelConnect()
        proceedInputStream.countDown()

        val result = withTimeout(2_000) { connectDeferred.await() }
        assertTrue(result.isFailure)
        assertEquals(ConnectionState.Disconnected, client.connectionState.value)
        assertTrue(transportClosed.get())
        client.disconnect()
    }

    @Test
    fun `GeminiLiveClient finishUtterance is bounded by finalizeTimeoutMs when setup stalls`(): Unit = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .webSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        // Intentionally never send setupComplete
                    }
                })
                .build()
        )
        val okHttp = OkHttpClient()
        val client = GeminiLiveClient(
            okHttpClient = okHttp,
            baseWsUrl = "ws://${server.hostName}:${server.port}/ws",
            finalizeTimeoutMs = 150L,
            base64Encoder = { Base64.getEncoder().encodeToString(it) }
        )

        try {
            val audio = Channel<ByteArray>(capacity = 4)
            client.startUtterance(this, "secret-key", "gemini-3.5-transcribe-live", audio)
            val startNs = System.nanoTime()
            withTimeout(1_000) {
                client.finishUtterance(this@runBlocking)
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("finishUtterance took ${elapsedMs}ms, expected < 900ms", elapsedMs < 900L)
            audio.close()
        } finally {
            client.close()
            okHttp.dispatcher.executorService.shutdown()
            okHttp.connectionPool.evictAll()
        }
    }

    @Test
    fun `GeminiLiveClient close emits fallback usage when active connection closes without drainAndDetach`() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .webSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.contains("\"setup\"")) {
                            webSocket.send("{\"setupComplete\":{}}".encodeUtf8())
                        } else if (text.contains("activityEnd")) {
                            webSocket.send(
                                """{"serverContent":{"inputTranscription":{"text":"測試輸出"},"turnComplete":true}}""".encodeUtf8()
                            )
                        }
                    }
                })
                .build()
        )

        val okHttp = OkHttpClient()
        val deltas = CopyOnWriteArrayList<UsageDelta>()
        val client = GeminiLiveClient(
            okHttpClient = okHttp,
            baseWsUrl = "ws://${server.hostName}:${server.port}/ws",
            base64Encoder = { Base64.getEncoder().encodeToString(it) },
            onUsageReported = { deltas += it }
        )

        try {
            val audio = Channel<ByteArray>(capacity = 4)
            audio.send(ByteArray(32_000) { 1 })
            audio.close()
            client.startUtterance(this, "secret-key", "gemini-3.5-transcribe-live", audio)
            delay(250)
            client.finishUtterance(this)
            delay(200)
            client.close()
            assertEquals(1, deltas.size)
            assertTrue(deltas.first().isEstimated)
        } finally {
            okHttp.dispatcher.executorService.shutdown()
            okHttp.connectionPool.evictAll()
        }
    }

    @Test
    fun `ModelRegistryClient breaks cyclic nextPageToken and deduplicates model IDs`() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """{"models":[{"name":"models/gemini-3.5-transcribe-live","displayName":"Transcribe","supportedGenerationMethods":["bidiGenerateContent"]}],"nextPageToken":"loop-token"}"""
                )
                .build()
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(
                    """{"models":[{"name":"models/gemini-3.5-transcribe-live","displayName":"Transcribe Dup","supportedGenerationMethods":["bidiGenerateContent"]},{"name":"models/gemini-2.5-flash-native-audio","displayName":"Flash","supportedGenerationMethods":["bidiGenerateContent"]}],"nextPageToken":"loop-token"}"""
                )
                .build()
        )

        val okHttp = OkHttpClient()
        val client = ModelRegistryClient(
            httpClient = okHttp,
            baseUrl = server.url("").toString().trimEnd('/')
        )

        try {
            val result = withTimeout(2_000) { client.fetchLiveModels("test-key") }
            assertTrue(result.isSuccess)
            val models = result.getOrThrow()
            assertEquals(listOf("gemini-3.5-transcribe-live", "gemini-2.5-flash-native-audio"), models.map { it.id })
        } finally {
            okHttp.dispatcher.executorService.shutdown()
            okHttp.connectionPool.evictAll()
        }
    }

    @Test
    fun `FloatingVoiceController ignores late onSessionFinal and onSessionError after collapse`() {
        val copies = AtomicInteger(0)
        val controller = FloatingVoiceController(
            sessionPort = object : FloatingVoiceSessionPort {
                override fun warmUp() = Unit
                override fun onMicPressed() = Unit
                override fun onMicReleased() = Unit
                override fun abort() = Unit
                override fun resetPhaseToIdle() = Unit
                override fun closeLiveClient() = Unit
            },
            copyToClipboard = {
                copies.incrementAndGet()
                true
            }
        )

        controller.expand()
        controller.collapse()

        controller.onSessionFinal("遲到的轉錄")
        controller.onSessionError(VoiceSessionError.GENERIC)
        controller.copyRecent(RecentTranscriptItem(1L, "離線複製"))

        assertEquals(0, copies.get())
        assertTrue(controller.uiState.value.recentTranscripts.isEmpty())
        assertNull(controller.uiState.value.error)
        assertFalse(controller.uiState.value.copiedNoticeVisible)
        assertFalse(controller.uiState.value.isExpanded)
    }
}
