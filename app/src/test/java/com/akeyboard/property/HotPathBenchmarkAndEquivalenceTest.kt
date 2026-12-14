// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.property

import com.akeyboard.live.GeminiLiveClient
import com.akeyboard.live.ServerEnvelope
import com.akeyboard.live.VoiceDictationSession
import com.akeyboard.util.DiagnosticLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class HotPathBenchmarkAndEquivalenceTest {

    @Serializable
    private data class LegacyAudioBlob(
        val mimeType: String = "audio/pcm;rate=16000",
        val data: String
    )

    @Serializable
    private data class LegacyAudioInput(val audio: LegacyAudioBlob)

    @Serializable
    private data class LegacyAudioEnvelope(val realtimeInput: LegacyAudioInput)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private fun legacySanitizeSingleLine(text: String): String {
        val edge = Regex(
            """^(?:[ \t]*[\r\n\u000B\u000C\u0085\u2028\u2029]+[ \t]*)+|(?:[ \t]*[\r\n\u000B\u000C\u0085\u2028\u2029]+[ \t]*)+$"""
        )
        val inner = Regex("""[ \t]*(?:[\r\n\u000B\u000C\u0085\u2028\u2029]+[ \t]*)+""")
        return inner.replace(edge.replace(text, ""), " ")
    }

    private fun legacySanitizeDetail(detail: String): String {
        if (detail.isBlank()) return ""
        val keyRegex = Regex("([?&]key=)[^&\\s]+", RegexOption.IGNORE_CASE)
        val apiRegex = Regex("""AIza[0-9A-Za-z_-]{10,}""")
        val bearerRegex = Regex("""(?i)Bearer\s+\S+""")
        val nlRegex = Regex("""[\r\n]+""")
        var cleaned = keyRegex.replace(detail, "$1REDACTED")
        cleaned = apiRegex.replace(cleaned, "REDACTED_KEY")
        cleaned = bearerRegex.replace(cleaned, "Bearer REDACTED")
        cleaned = nlRegex.replace(cleaned, " ").trim()
        return if (cleaned.length > 320) cleaned.take(319) + "…" else cleaned
    }

    @Test
    fun `fast paths match reference implementations byte-for-byte`() {
        val rng = Random(20261214L)
        repeat(200) { iter ->
            val pcm = ByteArray(rng.nextInt(16, 1280)) { rng.nextInt().toByte() }
            val b64 = Base64.getEncoder().encodeToString(pcm)
            val expected = json.encodeToString(LegacyAudioEnvelope(LegacyAudioInput(LegacyAudioBlob(data = b64))))
            val actual = GeminiLiveClient.encodeAudioFrameJson(b64)
            assertEquals("Audio JSON mismatch at iter=$iter", expected, actual)
        }

        val tokens = arrayOf("abc", "測試", " ", "\t", "\r", "\n", "\r\n", "\u2028", "\u2029", "\u0085", "😀")
        repeat(500) { iter ->
            val raw = buildString {
                repeat(rng.nextInt(0, 24)) { append(tokens[rng.nextInt(tokens.size)]) }
            }
            assertEquals(
                "sanitizeSingleLine mismatch at iter=$iter",
                legacySanitizeSingleLine(raw),
                VoiceDictationSession.sanitizeSingleLine(raw)
            )
        }

        val logPieces = arrayOf("conn=#1 ", "model=gemini ", "?key=secret123&a=1 ", "AIzaSyAbCdEfGhIjKlMnOp ", "Bearer tok999 ", "\r\n", "ok")
        repeat(300) { iter ->
            val raw = buildString {
                repeat(rng.nextInt(0, 12)) { append(logPieces[rng.nextInt(logPieces.size)]) }
            }
            assertEquals(
                "sanitizeDetail mismatch at iter=$iter",
                legacySanitizeDetail(raw),
                DiagnosticLog.sanitizeDetail(raw)
            )
        }
    }

    @Test
    fun `kotlin hot path microbenchmarks measure speedup`() {
        val cleanText = "Hello world this is a typical voice dictation transcript without any line breaks."
        val dirtyText = "  \r\n  First line \n\t second line \u2028 third line \r\n  "
        val audioB64 = Base64.getEncoder().encodeToString(ByteArray(1280) { 42 })
        val interimPayload = """{"serverContent":{"interimInputTranscription":{"text":"你好世界測試中"}}}"""
        val cleanLog = "conn=#4 model=gemini-3.5-transcribe-live frames=12 status=ok"

        // Warmup JIT
        repeat(2_000) {
            legacySanitizeSingleLine(cleanText)
            VoiceDictationSession.sanitizeSingleLine(cleanText)
            legacySanitizeSingleLine(dirtyText)
            VoiceDictationSession.sanitizeSingleLine(dirtyText)
            json.encodeToString(LegacyAudioEnvelope(LegacyAudioInput(LegacyAudioBlob(data = audioB64))))
            GeminiLiveClient.encodeAudioFrameJson(audioB64)
            json.decodeFromString<ServerEnvelope>(interimPayload)
            json.parseToJsonElement(interimPayload) as? JsonObject
            legacySanitizeDetail(cleanLog)
            DiagnosticLog.sanitizeDetail(cleanLog)
        }

        var sink = 0
        val sanitizeIters = 20_000
        val tSanLeg0 = System.nanoTime()
        repeat(sanitizeIters) { sink += legacySanitizeSingleLine(cleanText).length }
        val tSanLeg1 = System.nanoTime()
        repeat(sanitizeIters) { sink += VoiceDictationSession.sanitizeSingleLine(cleanText).length }
        val tSanFast1 = System.nanoTime()

        val tSanDirtyLeg0 = System.nanoTime()
        repeat(sanitizeIters) { sink += legacySanitizeSingleLine(dirtyText).length }
        val tSanDirtyLeg1 = System.nanoTime()
        repeat(sanitizeIters) { sink += VoiceDictationSession.sanitizeSingleLine(dirtyText).length }
        val tSanDirtyFast1 = System.nanoTime()

        val audioIters = 5_000
        val tAudLeg0 = System.nanoTime()
        repeat(audioIters) {
            sink += json.encodeToString(LegacyAudioEnvelope(LegacyAudioInput(LegacyAudioBlob(data = audioB64)))).length
        }
        val tAudLeg1 = System.nanoTime()
        repeat(audioIters) {
            sink += GeminiLiveClient.encodeAudioFrameJson(audioB64).length
        }
        val tAudFast1 = System.nanoTime()

        val parseIters = 5_000
        val tParseLeg0 = System.nanoTime()
        repeat(parseIters) {
            val env = json.decodeFromString<ServerEnvelope>(interimPayload)
            val obj = json.parseToJsonElement(interimPayload) as? JsonObject
            sink += (env.serverContent?.interimInputTranscription?.text?.length ?: 0) + (obj?.size ?: 0)
        }
        val tParseLeg1 = System.nanoTime()
        repeat(parseIters) {
            val env = json.decodeFromString<ServerEnvelope>(interimPayload)
            sink += env.serverContent?.interimInputTranscription?.text?.length ?: 0
        }
        val tParseFast1 = System.nanoTime()

        val logIters = 20_000
        val tLogLeg0 = System.nanoTime()
        repeat(logIters) { sink += legacySanitizeDetail(cleanLog).length }
        val tLogLeg1 = System.nanoTime()
        repeat(logIters) { sink += DiagnosticLog.sanitizeDetail(cleanLog).length }
        val tLogFast1 = System.nanoTime()

        fun report(name: String, legNs: Long, fastNs: Long, iters: Int) {
            val legPer = legNs.toDouble() / iters
            val fastPer = fastNs.toDouble() / iters
            val ratio = if (fastPer > 0.0) legPer / fastPer else 0.0
            println(
                "BENCH $name: legacy=${"%.1f".format(legPer)}ns/op fast=${"%.1f".format(fastPer)}ns/op speedup=${"%.2f".format(ratio)}x"
            )
        }

        report("sanitize_clean", tSanLeg1 - tSanLeg0, tSanFast1 - tSanLeg1, sanitizeIters)
        report("sanitize_dirty", tSanDirtyLeg1 - tSanDirtyLeg0, tSanDirtyFast1 - tSanDirtyLeg1, sanitizeIters)
        report("encode_audio_json", tAudLeg1 - tAudLeg0, tAudFast1 - tAudLeg1, audioIters)
        report("decode_interim_single_pass", tParseLeg1 - tParseLeg0, tParseFast1 - tParseLeg1, parseIters)
        report("diagnostic_sanitize_clean", tLogLeg1 - tLogLeg0, tLogFast1 - tLogLeg1, logIters)
        assertEquals(sink, sink)
    }
}
