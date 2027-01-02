package app.rho.core

import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.CliExecutionEnv
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.tools.TTS_SAMPLE_RATE
import app.rho.core.protocol.tools.TtsAudioStitcher
import app.rho.core.protocol.tools.TtsEngineKind
import app.rho.core.protocol.tools.TtsLanguageMode
import app.rho.core.protocol.tools.TtsSynthesisSummary
import app.rho.core.protocol.tools.TtsTextSegmenter
import app.rho.core.protocol.tools.TtsToolDriver
import app.rho.core.protocol.tools.TtsVoiceOptions
import app.rho.core.protocol.tools.TtsVoicePreset
import app.rho.core.protocol.workspace.WorkspaceFs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class TtsCliCommandTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeTtsToolDriver : TtsToolDriver {
        val g2pInputs = ArrayList<String>()
        val zhCalls = ArrayList<Pair<String, TtsVoiceOptions>>()
        val enCalls = ArrayList<Triple<String, Float, Int>>()

        override fun textToPinyin(text: String): String {
            g2pInputs.add(text)
            return "ni2 hao3"
        }

        override fun synthesizeChinesePinyin(pinyin: String, options: TtsVoiceOptions): ShortArray {
            zhCalls.add(pinyin to options)
            return sineWave(durationMs = 180, freqHz = 330.0, amp = 8_000.0)
        }

        override fun synthesizeEnglish(text: String, speed: Float, seed: Int): ShortArray {
            enCalls.add(Triple(text, speed, seed))
            return sineWave(durationMs = 160, freqHz = 440.0, amp = 16_000.0)
        }
    }

    @Test
    fun segmenterRoutesPureChineseAndPureEnglish() {
        val zhSegs = TtsTextSegmenter.segment("今天天气真不错！明天去公园吧。", TtsLanguageMode.AUTO)
        assertEquals(2, zhSegs.size)
        assertTrue(zhSegs.all { it.engine == TtsEngineKind.LVDOU })
        assertEquals("今天天气真不错！", zhSegs[0].text)
        assertEquals(TtsTextSegmenter.PAUSE_SENTENCE_MS, zhSegs[0].pauseAfterMs)
        assertEquals("明天去公园吧。", zhSegs[1].text)
        assertEquals(0, zhSegs[1].pauseAfterMs)

        val enSegs = TtsTextSegmenter.segment("Version 1.2.3 is ready. Dr. Smith approved it!", TtsLanguageMode.AUTO)
        assertEquals(2, enSegs.size)
        assertTrue(enSegs.all { it.engine == TtsEngineKind.KANTI })
        assertEquals("Version 1.2.3 is ready.", enSegs[0].text)
        assertEquals("Dr. Smith approved it!", enSegs[1].text)
    }

    @Test
    fun segmenterSplitsMixedBilingualAndKeepsContextNumbers() {
        val segs = TtsTextSegmenter.segment(
            "今天我在 GitHub 上看到了 lvdou-tts v1.2，2026年发布了，售价$19.99！",
            TtsLanguageMode.AUTO,
        )
        val pairs = segs.map { it.engine to it.text }
        assertTrue("Expected both LVDOU and KANTI segments: $pairs",
            segs.any { it.engine == TtsEngineKind.LVDOU } && segs.any { it.engine == TtsEngineKind.KANTI })
        assertTrue("Expected GitHub routed to KANTI: $pairs",
            pairs.any { it.first == TtsEngineKind.KANTI && it.second.contains("GitHub") })
        assertTrue("Expected lvdou-tts v1.2 routed to KANTI: $pairs",
            pairs.any { it.first == TtsEngineKind.KANTI && it.second.contains("lvdou-tts v1.2") })
        assertTrue("Expected 2026年 routed to LVDOU: $pairs",
            pairs.any { it.first == TtsEngineKind.LVDOU && it.second.contains("2026年") })
        assertTrue("Expected $19.99 routed to KANTI: $pairs",
            pairs.any { it.first == TtsEngineKind.KANTI && it.second.contains("$19.99") })
    }

    @Test
    fun segmenterWrapsLongEnglishBelowKantiLimit() {
        val longText = List(40) { "word$it" }.joinToString(" ")
        val segs = TtsTextSegmenter.segment(longText, TtsLanguageMode.EN)
        assertTrue("Expected multiple chunks for long English text", segs.size >= 2)
        assertTrue("Each chunk must stay bounded", segs.all { it.text.length <= 160 })
    }

    @Test
    fun stitcherNormalizesLoudnessTrimsSilenceAndEncodesValidWav() {
        val quiet = ShortArray(2400) + sineWave(200, 300.0, 2_000.0) + ShortArray(2400)
        val loud = sineWave(200, 440.0, 22_000.0)

        val normQuiet = TtsAudioStitcher.normalizeLoudness(TtsAudioStitcher.trimSilence(quiet))
        val normLoud = TtsAudioStitcher.normalizeLoudness(TtsAudioStitcher.trimSilence(loud))
        val rmsQuiet = rms(normQuiet)
        val rmsLoud = rms(normLoud)
        assertTrue("Quiet and loud segments should normalize to similar RMS ($rmsQuiet vs $rmsLoud)",
            kotlin.math.abs(rmsQuiet - rmsLoud) < 0.04)

        val stitched = TtsAudioStitcher.stitchSegments(listOf(quiet to 100, loud to 0), TTS_SAMPLE_RATE)
        assertTrue(stitched.isNotEmpty())
        val wav = TtsAudioStitcher.encodeWav16BitMono(stitched, TTS_SAMPLE_RATE)
        assertEquals(44 + stitched.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVEfmt ", String(wav, 8, 8, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        val parsedRate = (wav[24].toInt() and 0xFF) or
            ((wav[25].toInt() and 0xFF) shl 8) or
            ((wav[26].toInt() and 0xFF) shl 16) or
            ((wav[27].toInt() and 0xFF) shl 24)
        assertEquals(TTS_SAMPLE_RATE, parsedRate)
    }

    @Test
    fun cliCommandSynthesizesMixedAudioToWorkspace() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws"))
        val driver = FakeTtsToolDriver()
        val router = VirtualCliRouter(connectors = emptyList(), ttsDriver = driver)
        val env = CliExecutionEnv(
            enabledConnectors = emptySet(),
            contextFor = { ConnectorExecutionContext(isLoggedIn = false, grantedPermissions = emptySet(), defaultUserAgent = "test", cookieProvider = { null }) },
            workspaceFs = ws,
        )

        val res = router.execute("""tts "你好 GitHub 世界" -o audio/hello.wav --json""", env)
        assertFalse("Unexpected error: ${res.output}", res.isError)
        val summary = CoreJson.Default.decodeFromString(TtsSynthesisSummary.serializer(), res.output.trim())
        assertEquals("audio/hello.wav", summary.path)
        assertEquals(TTS_SAMPLE_RATE, summary.sampleRate)
        assertEquals(listOf("lvdou", "kanti"), summary.engines)
        assertTrue(summary.durationSec > 0.2)
        assertTrue(ws.resolve("audio/hello.wav").isFile)
        assertEquals(summary.bytes.toLong(), ws.resolve("audio/hello.wav").length())
        assertTrue(driver.g2pInputs.isNotEmpty())
        assertTrue(driver.zhCalls.isNotEmpty())
        assertTrue(driver.enCalls.isNotEmpty())
    }

    @Test
    fun cliCommandSupportsStdinFilePinyinAndVoicePresets() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws2"))
        ws.writeText("script.txt", "Hello from file.")
        val driver = FakeTtsToolDriver()
        val router = VirtualCliRouter(connectors = emptyList(), ttsDriver = driver)
        val env = CliExecutionEnv(
            enabledConnectors = emptySet(),
            contextFor = { ConnectorExecutionContext(isLoggedIn = false, grantedPermissions = emptySet(), defaultUserAgent = "test", cookieProvider = { null }) },
            workspaceFs = ws,
        )

        // 1. Stdin pipe
        val pipeRes = router.execute("""echo "Hello from pipe" | tts -o pipe.wav""", env)
        assertFalse("Pipe error: ${pipeRes.output}", pipeRes.isError)
        assertTrue(pipeRes.output.contains("Wrote pipe.wav"))
        assertTrue(ws.resolve("pipe.wav").isFile)

        // 2. Input file
        val fileRes = router.execute("""tts -f script.txt -l en -s 1.25 -o from_file.wav""", env)
        assertFalse("File error: ${fileRes.output}", fileRes.isError)
        assertEquals(1.25f, driver.enCalls.last().second, 0.001f)

        // 3. Raw pinyin + voice preset
        val beforeG2p = driver.g2pInputs.size
        val pyRes = router.execute("""tts --pinyin "zao3 shang4 hao3" -v uncle --pitch -2 -s 1.1 -o py.wav""", env)
        assertFalse("Pinyin error: ${pyRes.output}", pyRes.isError)
        assertEquals("Pinyin mode must bypass G2P", beforeG2p, driver.g2pInputs.size)
        val lastZh = driver.zhCalls.last()
        assertEquals("zao3 shang4 hao3", lastZh.first)
        assertEquals(TtsVoicePreset.UNCLE, lastZh.second.voice)
        assertEquals(-12f, lastZh.second.effectiveChinesePitch, 0.001f)
    }

    @Test
    fun cliCommandValidatesArgumentsAndAdvertisesInSystemPrompt() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws3"))
        val driver = FakeTtsToolDriver()
        val router = VirtualCliRouter(connectors = emptyList(), ttsDriver = driver)
        val env = CliExecutionEnv(
            enabledConnectors = emptySet(),
            contextFor = { ConnectorExecutionContext(isLoggedIn = false, grantedPermissions = emptySet(), defaultUserAgent = "test", cookieProvider = { null }) },
            workspaceFs = ws,
        )

        val helpRes = router.execute("tts -h", env)
        assertFalse(helpRes.isError)
        assertTrue(helpRes.output.contains("Offline bilingual TTS"))
        assertTrue(helpRes.output.contains("lvdou|robot|child"))

        val missingOut = router.execute("""tts "hello"""", env)
        assertTrue(missingOut.isError)
        assertTrue(missingOut.output.contains("-o"))

        val badSpeed = router.execute("""tts "hello" -s 5.0 -o a.wav""", env)
        assertTrue(badSpeed.isError)
        assertTrue(badSpeed.output.contains("--speed"))

        val prompt = router.buildSystemPromptSection(
            enabledConnectors = emptySet(),
            workspaceEnabled = true,
            contextFor = { ConnectorExecutionContext(false, emptySet(), "test", { null }) },
        )
        assertTrue("System prompt should list `tts` built-in", prompt.contains("`tts`"))
    }

    @Test
    fun bundledTtsAssetsHaveValidMagicHeaders() {
        val assetsDir = java.io.File("src/main/assets/tts")
        val lvdou = java.io.File(assetsDir, "lvdou-89kb.lvd")
        val g2p = java.io.File(assetsDir, "zhima-g2p-10kb.zg2u")
        assertTrue("Missing ${lvdou.path}", lvdou.isFile)
        assertTrue("Missing ${g2p.path}", g2p.isFile)
        assertEquals("LVD2", String(lvdou.readBytes().copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("ZG2U", String(g2p.readBytes().copyOfRange(0, 4), Charsets.US_ASCII))
    }

    private companion object {
        fun sineWave(durationMs: Int, freqHz: Double, amp: Double): ShortArray {
            val n = (TTS_SAMPLE_RATE * durationMs) / 1000
            return ShortArray(n) { i ->
                (sin(2.0 * PI * freqHz * i / TTS_SAMPLE_RATE) * amp).roundToInt().toShort()
            }
        }

        fun rms(pcm: ShortArray): Double {
            if (pcm.isEmpty()) return 0.0
            var sum = 0.0
            for (s in pcm) {
                val v = s / 32768.0
                sum += v * v
            }
            return sqrt(sum / pcm.size)
        }
    }
}
