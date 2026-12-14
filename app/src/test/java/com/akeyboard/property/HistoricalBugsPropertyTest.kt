// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.property

import android.bluetooth.BluetoothAdapter
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import com.akeyboard.bridge.BluetoothBridgeClient
import com.akeyboard.bridge.BluetoothReadiness
import com.akeyboard.bridge.ReadinessStatus
import com.akeyboard.data.MAX_RECENT_TRANSCRIPTS
import com.akeyboard.data.ModelRegistryClient
import com.akeyboard.data.ModelRegistryException
import com.akeyboard.data.ModelUsageStats
import com.akeyboard.data.RecentTranscriptItem
import com.akeyboard.data.UsageDelta
import com.akeyboard.data.UsageRepository
import com.akeyboard.data.UsageStore
import com.akeyboard.data.UsageStoreSerializer
import com.akeyboard.data.appendRecentTranscript
import com.akeyboard.data.toSummary
import com.akeyboard.floating.FloatingVoiceController
import com.akeyboard.floating.FloatingVoiceSessionPort
import com.akeyboard.floating.computeDismissTargetPlacement
import com.akeyboard.floating.isBubbleInDismissTarget
import com.akeyboard.live.ConnectionUsageTracker
import com.akeyboard.live.GeminiLiveClient
import com.akeyboard.live.LiveError
import com.akeyboard.live.ModalityTokenCount
import com.akeyboard.live.ServerError
import com.akeyboard.live.UsageMetadata
import com.akeyboard.live.VoiceDictationSession
import com.akeyboard.live.VoiceSessionError
import com.akeyboard.live.VoiceSessionPhase
import com.akeyboard.remote.PendingConnect
import com.akeyboard.remote.PendingConnectDecision
import com.akeyboard.remote.RemoteBlocker
import com.akeyboard.remote.RemoteDictationViewModel
import com.akeyboard.settings.AppUpdateUiState
import com.akeyboard.settings.isSetupComplete
import com.akeyboard.settings.resolveAppUpdateUiState
import com.akeyboard.util.DiagnosticLog
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import kotlin.random.Random

class HistoricalBugsPropertyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    companion object {
        private const val SEED = 20261214L
        private val LINE_BREAK_CHARS = charArrayOf(
            '\r', '\n', '\u000B', '\u000C', '\u0085', '\u2028', '\u2029'
        )
        private val SAMPLE_TOKENS = arrayOf(
            "a", "hello", "世界", "測試", "😀", "🚀", " ", "\t",
            "\r", "\n", "\r\n", "\u000B", "\u000C", "\u0085", "\u2028", "\u2029",
            "foo", "bar", "123", "，", "。"
        )
        private val UNICODE_PIECES = arrayOf(
            "a", "Z", " ", "中", "文", "語", "😀", "👨‍👩‍👧", "\t", "!", "é"
        )
    }

    private fun randomText(rng: Random, maxTokens: Int = 24): String {
        val count = rng.nextInt(0, maxTokens + 1)
        return buildString {
            repeat(count) {
                append(SAMPLE_TOKENS[rng.nextInt(SAMPLE_TOKENS.size)])
            }
        }
    }

    private fun randomUnicodeNoNewline(rng: Random, maxLen: Int = 80): String {
        val count = rng.nextInt(0, maxLen + 1)
        return buildString {
            repeat(count) {
                append(UNICODE_PIECES[rng.nextInt(UNICODE_PIECES.size)])
            }
        }
    }

    private fun randomAlphaNum(rng: Random, minLen: Int, maxLen: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
        val len = rng.nextInt(minLen, maxLen + 1)
        return buildString(len) {
            repeat(len) { append(alphabet[rng.nextInt(alphabet.length)]) }
        }
    }

    // Bug c0a67ab: newline guard & appendPendingUtterance
    @Test
    fun `newline guard removes all line breaks and is idempotent across 500 samples`() {
        val rng = Random(SEED)
        repeat(500) { iter ->
            val raw = randomText(rng)
            val clean = VoiceDictationSession.sanitizeSingleLine(raw)
            assertFalse(
                "seed=$SEED iter=$iter raw=${raw.encodeToByteArray().toList()} still contained linebreak in '$clean'",
                clean.any { it in LINE_BREAK_CHARS }
            )
            assertEquals(
                "seed=$SEED iter=$iter sanitizeSingleLine not idempotent",
                clean,
                VoiceDictationSession.sanitizeSingleLine(clean)
            )

            val prev = randomText(rng)
            val joined = RemoteDictationViewModel.appendPendingUtterance(prev, raw)
            assertFalse(
                "seed=$SEED iter=$iter joined contained linebreak",
                joined.any { it in LINE_BREAK_CHARS }
            )
            val cleanAddition = VoiceDictationSession.sanitizeSingleLine(raw)
            if (cleanAddition.isEmpty()) {
                assertEquals(
                    "seed=$SEED iter=$iter empty addition altered sanitized prev",
                    VoiceDictationSession.sanitizeSingleLine(prev),
                    joined
                )
            }
        }
    }

    // Bug f5f0d28: recent transcript history cap, ordering, and blank rejection
    @Test
    fun `recent transcript history maintains bound, newest-first order, and blank immunity`() {
        val rng = Random(SEED + 1)
        repeat(200) { iter ->
            var history = emptyList<RecentTranscriptItem>()
            val maxItems = rng.nextInt(-1, 7)
            var nextId = 1L
            val accepted = mutableListOf<String>()

            repeat(12) {
                val input = randomText(rng, 10)
                val before = history
                val after = appendRecentTranscript(history, nextId++, input, maxItems)
                val expectedClean = VoiceDictationSession.sanitizeSingleLine(input).trim()

                if (expectedClean.isEmpty() || maxItems <= 0) {
                    assertEquals("seed=$SEED iter=$iter should not change on blank/non-positive", before, after)
                } else {
                    accepted.add(0, expectedClean)
                    val expectedSize = minOf(accepted.size, maxItems)
                    assertEquals("seed=$SEED iter=$iter size mismatch", expectedSize, after.size)
                    assertEquals(
                        "seed=$SEED iter=$iter order/content mismatch",
                        accepted.take(expectedSize),
                        after.map { it.text }
                    )
                    assertTrue(
                        "seed=$SEED iter=$iter item contained line break",
                        after.none { item -> item.text.any { it in LINE_BREAK_CHARS } }
                    )
                }
                history = after
            }
        }
        assertEquals(3, MAX_RECENT_TRANSCRIPTS)
    }

    // Bugs 8f1251a & f5f0d28: UTF-8 resend chunking + prefix trim
    @Test
    fun `UTF-8 resend chunking is lossless, byte-bounded, surrogate-safe, and invertible`() {
        val rng = Random(SEED + 2)
        repeat(500) { iter ->
            val text = randomUnicodeNoNewline(rng, 90)
            val maxBytes = if (iter < 50) rng.nextInt(1, 4) else rng.nextInt(4, 97)
            val chunks = RemoteDictationViewModel.splitPendingForResend(text, maxBytes)

            assertEquals(
                "seed=$SEED iter=$iter maxBytes=$maxBytes concatenation mismatch",
                text,
                chunks.joinToString("")
            )

            for ((idx, chunk) in chunks.withIndex()) {
                assertTrue("seed=$SEED iter=$iter empty chunk at $idx", chunk.isNotEmpty())
                assertFalse(
                    "seed=$SEED iter=$iter leading low surrogate at $idx",
                    chunk.first().isLowSurrogate()
                )
                assertFalse(
                    "seed=$SEED iter=$iter trailing high surrogate at $idx",
                    chunk.last().isHighSurrogate()
                )
                val byteLen = chunk.toByteArray(Charsets.UTF_8).size
                if (maxBytes >= 4) {
                    assertTrue(
                        "seed=$SEED iter=$iter chunk byteLen=$byteLen exceeded maxBytes=$maxBytes",
                        byteLen <= maxBytes
                    )
                }
            }

            var remaining = text
            for (chunk in chunks) {
                remaining = RemoteDictationViewModel.trimAcknowledgedPrefix(remaining, chunk)
            }
            assertEquals("seed=$SEED iter=$iter trim did not exhaust text", "", remaining)
        }
    }

    // Bugs f5f0d28, dda2158, 7b55381: secret redaction & DiagnosticLog ring buffer
    @Test
    fun `DiagnosticLog sanitizes secrets, line breaks, and length and bounds ring buffer`() {
        val rng = Random(SEED + 3)
        DiagnosticLog.clear()

        repeat(300) { iter ->
            val qSecret = randomAlphaNum(rng, 8, 24)
            val aizaSecret = "AIza" + randomAlphaNum(rng, 12, 24)
            val bearerSecret = randomAlphaNum(rng, 10, 24)
            val pad = "x".repeat(rng.nextInt(0, 420))
            val raw = "https://host/ws?key=$qSecret&other=1 $aizaSecret\r\nBearer $bearerSecret\n$pad"

            val cleaned = DiagnosticLog.sanitizeDetail(raw)
            assertFalse("seed=$SEED iter=$iter leaked query key", cleaned.contains(qSecret))
            assertFalse("seed=$SEED iter=$iter leaked AIza key", cleaned.contains(aizaSecret))
            assertFalse("seed=$SEED iter=$iter leaked Bearer token", cleaned.contains(bearerSecret))
            assertFalse("seed=$SEED iter=$iter contained CR/LF", cleaned.contains('\r') || cleaned.contains('\n'))
            assertTrue("seed=$SEED iter=$iter exceeded max len: ${cleaned.length}", cleaned.length <= 320)
        }

        DiagnosticLog.clear()
        val totalLogs = DiagnosticLog.MAX_ENTRIES + 80
        repeat(totalLogs) { idx ->
            DiagnosticLog.record("Prop", "ev", "seq=$idx")
        }
        val entries = DiagnosticLog.entries()
        assertEquals(DiagnosticLog.MAX_ENTRIES, entries.size)
        assertTrue(entries.first().endsWith("seq=80"))
        assertTrue(entries.last().endsWith("seq=${totalLogs - 1}"))
        DiagnosticLog.clear()
    }

    // Bug dda2158: regional availability guard priority
    @Test
    fun `regional block markers take precedence over HTTP and WS status codes`() {
        val rng = Random(SEED + 4)
        val regionPhrases = arrayOf(
            "User location is not supported for the API use.",
            "Regional restrictions apply to this request",
            "FAILED_PRECONDITION: location blocked"
        )
        val codes = intArrayOf(400, 401, 403, 429, 500, 503)
        val okHttp = OkHttpClient()
        val registry = ModelRegistryClient(okHttp)
        val live = GeminiLiveClient(okHttpClient = okHttp)

        try {
            repeat(200) { iter ->
                val phrase = regionPhrases[rng.nextInt(regionPhrases.size)]
                val code = codes[rng.nextInt(codes.size)]
                val noise = randomAlphaNum(rng, 4, 20)
                val body = "$noise $phrase API_KEY_INVALID quota"

                val httpErr = registry.mapHttpError(code, body)
                assertTrue(
                    "seed=$SEED iter=$iter expected RegionNotSupported for code=$code, got $httpErr",
                    httpErr is ModelRegistryException.RegionNotSupported
                )

                val wsServerErr = live.mapServerError(
                    ServerError(code = code, message = body, status = "FAILED_PRECONDITION")
                )
                assertEquals(
                    "seed=$SEED iter=$iter ServerError priority mismatch",
                    LiveError.RegionNotSupported,
                    wsServerErr
                )

                val wsCloseErr = live.mapCloseError(if (rng.nextBoolean()) 1007 else 1008, body)
                assertEquals(
                    "seed=$SEED iter=$iter CloseError priority mismatch",
                    LiveError.RegionNotSupported,
                    wsCloseErr
                )
            }
        } finally {
            okHttp.dispatcher.executorService.shutdown()
            okHttp.connectionPool.evictAll()
        }
    }

    // Bugs 7f547f1, 7b55381, 72675bb: ConnectionUsageTracker monotonicity & fallback dedup
    @Test
    fun `ConnectionUsageTracker produces non-negative deltas, single request, and mutually exclusive fallback`() {
        val rng = Random(SEED + 5)
        repeat(300) { iter ->
            val tracker = ConnectionUsageTracker("gemini-3.5-transcribe-live")
            if (rng.nextBoolean()) {
                tracker.recordAudioBytes(rng.nextInt(1, 64_000))
            }
            if (rng.nextBoolean()) {
                tracker.recordFinalTranscriptChars(rng.nextInt(1, 120))
            }

            var totalReq = 0L
            var sawOfficial = false
            val frames = rng.nextInt(0, 8)
            repeat(frames) {
                val meta = UsageMetadata(
                    promptTokenCount = if (rng.nextInt(5) == 0) null else rng.nextInt(-20, 500),
                    responseTokenCount = if (rng.nextInt(5) == 0) null else rng.nextInt(-20, 200),
                    thoughtsTokenCount = if (rng.nextInt(5) == 0) null else rng.nextInt(-10, 100),
                    cachedContentTokenCount = if (rng.nextInt(5) == 0) null else rng.nextInt(-10, 100),
                    totalTokenCount = if (rng.nextInt(3) == 0) null else rng.nextInt(-20, 900),
                    promptTokensDetails = listOf(
                        ModalityTokenCount("AUDIO", rng.nextInt(-10, 400)),
                        ModalityTokenCount("TEXT", rng.nextInt(0, 50))
                    )
                )
                val delta = tracker.computeDelta(meta)
                if (delta != null) {
                    sawOfficial = true
                    assertTrue("seed=$SEED iter=$iter negative delta $delta", delta.requests >= 0L)
                    assertTrue(delta.promptTokens >= 0L)
                    assertTrue(delta.responseTokens >= 0L)
                    assertTrue(delta.thoughtsTokens >= 0L)
                    assertTrue(delta.cachedTokens >= 0L)
                    assertTrue(delta.totalTokens >= 0L)
                    assertTrue(delta.audioInputTokens >= 0L)
                    assertTrue(delta.hasAnyUsage)
                    assertFalse(delta.isEstimated)
                    totalReq += delta.requests
                }
            }

            assertTrue("seed=$SEED iter=$iter official requests=$totalReq > 1", totalReq <= 1L)

            val fb1 = tracker.buildFallbackDeltaIfNeeded()
            val fb2 = tracker.buildFallbackDeltaIfNeeded()
            assertNull("seed=$SEED iter=$iter second fallback must always be null", fb2)
            if (sawOfficial) {
                assertNull("seed=$SEED iter=$iter fallback must be null after official usage", fb1)
            } else if (fb1 != null) {
                assertTrue(fb1.isEstimated)
                assertEquals(1L, fb1.requests)
                assertEquals(fb1.promptTokens + fb1.responseTokens, fb1.totalTokens)
            }
        }
    }

    private object TestOkioSerializer : OkioSerializer<UsageStore> {
        override val defaultValue: UsageStore = UsageStoreSerializer.defaultValue

        override suspend fun readFrom(source: BufferedSource): UsageStore {
            return UsageStoreSerializer.readFrom(source.inputStream())
        }

        override suspend fun writeTo(t: UsageStore, sink: BufferedSink) {
            UsageStoreSerializer.writeTo(t, sink.outputStream())
        }
    }

    private fun createUsageDataStore(fileName: String, scope: CoroutineScope): DataStore<UsageStore> {
        return DataStoreFactory.create(
            storage = OkioStorage(
                fileSystem = FileSystem.SYSTEM,
                serializer = TestOkioSerializer
            ) {
                File(tempFolder.root, fileName).toOkioPath()
            },
            corruptionHandler = ReplaceFileCorruptionHandler { UsageStore() },
            scope = scope
        )
    }

    // Bugs 7f547f1, 72675bb: UsageRepository retention, allTime conservation, and toSummary ordering
    @Test
    fun `UsageRepository preserves allTime totals across retention pruning and orders summary cleanly`() = runBlocking {
        val rng = Random(SEED + 6)
        val models = arrayOf("models/gemini-3.5-transcribe-live", "gemini-2.5-flash-native-audio-latest", "model-c")
        val baseDate = LocalDate.of(2026, 7, 1)

        repeat(40) { iter ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var currentDay = baseDate
            val ds = createUsageDataStore("prop_usage_$iter.json", scope)
            val repo = UsageRepository(ds, todayProvider = { currentDay }, retentionDays = 90L)
            val expectedAllTime = mutableMapOf<String, Long>()
            val expectedRequests = mutableMapOf<String, Long>()

            try {
                var dayOffset = 0L
                repeat(12) {
                    dayOffset += rng.nextLong(0, 20)
                    currentDay = baseDate.plusDays(dayOffset)
                    val rawModel = models[rng.nextInt(models.size)]
                    val normModel = rawModel.removePrefix("models/")
                    val req = rng.nextLong(0, 3)
                    val prompt = rng.nextLong(0, 500)
                    val resp = rng.nextLong(0, 200)
                    val total = prompt + resp
                    val est = rng.nextBoolean()

                    val delta = UsageDelta(
                        modelId = rawModel,
                        requests = req,
                        promptTokens = prompt,
                        responseTokens = resp,
                        totalTokens = total,
                        audioInputTokens = prompt,
                        isEstimated = est
                    )
                    repo.record(delta)
                    if (delta.hasAnyUsage) {
                        expectedAllTime[normModel] = (expectedAllTime[normModel] ?: 0L) + total
                        expectedRequests[normModel] = (expectedRequests[normModel] ?: 0L) + req
                    }
                }

                val store = repo.usage.first()
                val cutoff = currentDay.minusDays(89L)
                for (dateKey in store.daily.keys) {
                    val d = LocalDate.parse(dateKey)
                    assertFalse("seed=$SEED iter=$iter stale date $d < $cutoff", d.isBefore(cutoff))
                }
                for ((m, expectedTok) in expectedAllTime) {
                    assertEquals(
                        "seed=$SEED iter=$iter allTime mismatch for $m",
                        expectedTok,
                        store.allTime[m]?.totalTokens ?: 0L
                    )
                    assertEquals(
                        "seed=$SEED iter=$iter request count mismatch for $m",
                        expectedRequests[m] ?: 0L,
                        store.allTime[m]?.requests ?: 0L
                    )
                }

                val summary = store.toSummary(currentDay)
                assertTrue(summary.todayTokens in 0L..summary.last30DaysTokens)
                assertTrue(summary.last30DaysTokens <= summary.allTimeTokens)
                assertTrue(summary.todayRequests in 0L..summary.last30DaysRequests)
                assertTrue(summary.last30DaysRequests <= summary.allTimeRequests)

                val dates = summary.dailyEntries.map { it.date }
                assertEquals(dates.sortedDescending(), dates)
                for (dayEntry in summary.dailyEntries) {
                    val sorted = dayEntry.models.sortedWith(
                        compareByDescending<com.akeyboard.data.ModelUsageEntry> { it.stats.totalTokens }
                            .thenBy { it.modelId }
                    )
                    assertEquals(sorted, dayEntry.models)
                }
            } finally {
                scope.cancel()
            }
        }
    }

    // Bug 200f805: floating dismiss geometry & hysteresis monotonicity
    @Test
    fun `floating dismiss geometry respects insets and hysteresis monotonicity`() {
        val rng = Random(SEED + 7)
        repeat(500) { iter ->
            val screenW = rng.nextInt(320, 3000)
            val screenH = rng.nextInt(480, 3200)
            val insetL = rng.nextInt(0, 120)
            val insetT = rng.nextInt(0, 150)
            val insetR = rng.nextInt(0, 120)
            val insetB = rng.nextInt(0, 180)
            val targetSize = rng.nextInt(40, 220)
            val bottomMargin = rng.nextInt(0, 100)

            val p = computeDismissTargetPlacement(
                screenWidth = screenW,
                screenHeight = screenH,
                insetLeft = insetL,
                insetTop = insetT,
                insetRight = insetR,
                insetBottom = insetB,
                targetSizePx = targetSize,
                bottomMarginPx = bottomMargin
            )
            assertTrue("seed=$SEED iter=$iter x=${p.x} < insetL=$insetL", p.x >= insetL)
            assertTrue("seed=$SEED iter=$iter y=${p.y} < insetT=$insetT", p.y >= insetT)
            assertEquals(p.x + targetSize / 2f, p.centerX, 0.001f)
            assertEquals(p.y + targetSize / 2f, p.centerY, 0.001f)

            val bx = rng.nextInt(0, screenW)
            val by = rng.nextInt(0, screenH)
            val bw = rng.nextInt(20, 200)
            val bh = rng.nextInt(20, 200)
            val radius = rng.nextInt(20, 300).toFloat()

            val enterArmed = isBubbleInDismissTarget(
                bubbleX = bx,
                bubbleY = by,
                bubbleWidth = bw,
                bubbleHeight = bh,
                targetCenterX = p.centerX,
                targetCenterY = p.centerY,
                hitRadiusPx = radius,
                currentlyArmed = false
            )
            val stayArmed = isBubbleInDismissTarget(
                bubbleX = bx,
                bubbleY = by,
                bubbleWidth = bw,
                bubbleHeight = bh,
                targetCenterX = p.centerX,
                targetCenterY = p.centerY,
                hitRadiusPx = radius,
                currentlyArmed = true
            )
            if (enterArmed) {
                assertTrue(
                    "seed=$SEED iter=$iter armed entry must imply armed retention",
                    stayArmed
                )
            }
        }
    }

    // Bug 200f805: FloatingVoiceController state machine invariants under arbitrary action sequences
    @Test
    fun `FloatingVoiceController preserves collapsed-clean, history-bound, and keepScreenOn invariants`() {
        val rng = Random(SEED + 8)
        val phases = VoiceSessionPhase.entries.toTypedArray()
        val errors = VoiceSessionError.entries.toTypedArray()

        repeat(300) { iter ->
            var clipboardSucceeds = true
            val port = object : FloatingVoiceSessionPort {
                override fun warmUp() = Unit
                override fun onMicPressed() = Unit
                override fun onMicReleased() = Unit
                override fun abort() = Unit
                override fun resetPhaseToIdle() = Unit
                override fun closeLiveClient() = Unit
            }
            val controller = FloatingVoiceController(
                sessionPort = port,
                copyToClipboard = { clipboardSucceeds }
            )

            repeat(30) { step ->
                clipboardSucceeds = rng.nextBoolean()
                when (rng.nextInt(11)) {
                    0 -> controller.expand()
                    1 -> controller.collapse()
                    2 -> controller.onMicPressed()
                    3 -> controller.onMicReleased()
                    4 -> controller.onSessionPhaseChanged(phases[rng.nextInt(phases.size)])
                    5 -> controller.onSessionInterim(randomText(rng, 8))
                    6 -> controller.onSessionFinal(randomText(rng, 8))
                    7 -> controller.onSessionFinishComposing()
                    8 -> controller.onSessionError(errors[rng.nextInt(errors.size)])
                    9 -> controller.uiState.value.recentTranscripts.firstOrNull()?.let { controller.copyRecent(it) }
                    10 -> if (rng.nextBoolean()) controller.clearRecent() else controller.clearError()
                }

                val st = controller.uiState.value
                assertTrue(
                    "seed=$SEED iter=$iter step=$step recent size=${st.recentTranscripts.size} > 3",
                    st.recentTranscripts.size <= MAX_RECENT_TRANSCRIPTS
                )
                assertEquals(
                    "seed=$SEED iter=$iter step=$step keepScreenOn invariant violated",
                    st.isExpanded && (st.phase == VoiceSessionPhase.RECORDING || st.phase == VoiceSessionPhase.FINALIZING),
                    st.keepScreenOn
                )
                if (!st.isExpanded) {
                    assertEquals("seed=$SEED iter=$iter step=$step collapsed phase", VoiceSessionPhase.IDLE, st.phase)
                    assertEquals("seed=$SEED iter=$iter step=$step collapsed interim", "", st.interimText)
                    assertNull("seed=$SEED iter=$iter step=$step collapsed error", st.error)
                    assertFalse("seed=$SEED iter=$iter step=$step collapsed copiedNoticeVisible", st.copiedNoticeVisible)
                    assertFalse("seed=$SEED iter=$iter step=$step collapsed keepScreenOn", st.keepScreenOn)
                }
            }
        }
    }

    // Bugs 8f1251a, c0a67ab, 542bb3b: Exhaustive verification of priority decision lattices
    @Test
    fun `priority decision lattices cover full Cartesian product consistently`() {
        val adapterStates = intArrayOf(
            BluetoothAdapter.STATE_OFF,
            BluetoothAdapter.STATE_TURNING_ON,
            BluetoothAdapter.STATE_ON,
            BluetoothAdapter.STATE_TURNING_OFF
        )
        for (hw in listOf(false, true)) {
            for (perm in listOf(false, true)) {
                for (state in adapterStates) {
                    for (paired in listOf(false, true)) {
                        val status = BluetoothBridgeClient.evaluateReadinessStatus(hw, perm, state, paired)
                        when {
                            !hw -> assertEquals(ReadinessStatus.NO_HARDWARE, status)
                            !perm -> assertEquals(ReadinessStatus.PERMISSION_MISSING, status)
                            state == BluetoothAdapter.STATE_TURNING_ON ->
                                assertEquals(ReadinessStatus.BLUETOOTH_TURNING_ON, status)
                            state != BluetoothAdapter.STATE_ON ->
                                assertEquals(ReadinessStatus.BLUETOOTH_OFF, status)
                            !paired -> assertEquals(ReadinessStatus.NO_PAIRED_DEVICES, status)
                            else -> assertEquals(ReadinessStatus.READY, status)
                        }
                    }
                }
            }
        }

        val readinessCases = listOf(
            BluetoothReadiness.NoHardware,
            BluetoothReadiness.PermissionMissing,
            BluetoothReadiness.BluetoothDisabled(false),
            BluetoothReadiness.BluetoothDisabled(true),
            BluetoothReadiness.NoPairedDevices,
            BluetoothReadiness.Ready(emptyList())
        )
        for (r in readinessCases) {
            for (mic in listOf(false, true)) {
                for (key in listOf(null, false, true)) {
                    val blocker = RemoteDictationViewModel.deriveRemoteBlocker(r, mic, key)
                    if (r is BluetoothReadiness.NoHardware) {
                        assertEquals(RemoteBlocker.NoHardware, blocker)
                    } else if (r is BluetoothReadiness.PermissionMissing || !mic) {
                        assertTrue(blocker is RemoteBlocker.PermissionsMissing)
                    } else if (r is BluetoothReadiness.BluetoothDisabled) {
                        assertEquals(RemoteBlocker.BluetoothDisabled(r.turningOn), blocker)
                    } else if (r is BluetoothReadiness.NoPairedDevices) {
                        assertEquals(RemoteBlocker.NoPairedDevices, blocker)
                    } else if (key == false) {
                        assertEquals(RemoteBlocker.ApiKeyMissing, blocker)
                    } else {
                        assertNull(blocker)
                    }
                }
            }
        }

        val pending = PendingConnect("AA:BB:CC:DD:EE:FF", expiresAtElapsedMs = 100L)
        for (p in listOf(null, pending)) {
            for (now in listOf(50L, 100L, 150L)) {
                for (r in readinessCases) {
                    for (match in listOf(false, true)) {
                        val dec = RemoteDictationViewModel.evaluatePendingConnect(p, now, r, match)
                        if (p == null) {
                            assertEquals(PendingConnectDecision.None, dec)
                        } else if (now >= p.expiresAtElapsedMs) {
                            assertEquals(PendingConnectDecision.Expired, dec)
                        } else if (r is BluetoothReadiness.Ready) {
                            assertEquals(
                                if (match) PendingConnectDecision.ConnectAddress(p.address) else PendingConnectDecision.DeviceMissing,
                                dec
                            )
                        }
                    }
                }
            }
        }

        val availabilities = intArrayOf(
            UpdateAvailability.UNKNOWN,
            UpdateAvailability.UPDATE_NOT_AVAILABLE,
            UpdateAvailability.UPDATE_AVAILABLE
        )
        val statuses = intArrayOf(
            InstallStatus.UNKNOWN,
            InstallStatus.PENDING,
            InstallStatus.DOWNLOADING,
            InstallStatus.INSTALLING,
            InstallStatus.DOWNLOADED,
            InstallStatus.INSTALLED
        )
        for (av in availabilities) {
            for (st in statuses) {
                for (flex in listOf(false, true)) {
                    for (ui in listOf(false, true)) {
                        val out = resolveAppUpdateUiState(av, st, flex, 99, ui)
                        if (st == InstallStatus.DOWNLOADED) {
                            assertEquals(AppUpdateUiState.Downloaded, out)
                        } else if (st == InstallStatus.DOWNLOADING || st == InstallStatus.PENDING || st == InstallStatus.INSTALLING) {
                            assertEquals(AppUpdateUiState.Downloading, out)
                        } else if (av == UpdateAvailability.UPDATE_AVAILABLE && flex) {
                            assertEquals(AppUpdateUiState.Available(99), out)
                        } else if (ui) {
                            assertEquals(AppUpdateUiState.UpToDate, out)
                        } else {
                            assertEquals(AppUpdateUiState.Idle, out)
                        }
                    }
                }
            }
        }

        for (k in listOf(false, true)) {
            for (o in listOf(false, true)) {
                for (m in listOf(false, true)) {
                    assertEquals(k && o && m, isSetupComplete(k, o, m))
                }
            }
        }
    }
}
