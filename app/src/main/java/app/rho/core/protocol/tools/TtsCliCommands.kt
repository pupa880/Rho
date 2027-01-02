package app.rho.core.protocol.tools

import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.shell.core.CliErrorCode as ShellErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.commandSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.Locale
import kotlin.coroutines.coroutineContext

private const val MAX_TTS_INPUT_CHARS = 3_000

/**
 * Serializes native TTS synthesis on a dedicated I/O lane so concurrent tool invocations never
 * contend on static native engine buffers or starve UI/Default pools.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private val TTS_TOOL_DISPATCHER = Dispatchers.IO.limitedParallelism(1)

@Serializable
data class TtsSynthesisSummary(
    val path: String,
    val durationSec: Double,
    val sampleRate: Int,
    val bytes: Int,
    val segments: Int,
    val engines: List<String>,
)

/**
 * Offline bilingual text-to-speech command (`tts`) exposed inside the workspace virtual CLI.
 * Uses Lvdou (Chinese) and Kanti Tiny (English) at 24 kHz mono PCM and writes a `.wav` file
 * to the conversation workspace.
 */
internal fun ttsCliCommands(
    ttsDriver: TtsToolDriver?,
    workspaceFs: WorkspaceFs,
): List<CommandSpec> = listOf(
    commandSpec(
        name = "tts",
        category = CommandCategory.DOC,
        summary = "Synthesize offline Chinese/English speech to a workspace WAV audio file",
        usage = buildTtsUsage(),
        handlesOwnHelp = true,
    ) { ctx ->
        execTts(
            args = ctx.args,
            stdin = ctx.stdin,
            cwd = ctx.cwd,
            shellFs = ctx.fs,
            workspaceFs = workspaceFs,
            ttsDriver = ttsDriver,
        )
    },
)

private fun buildTtsUsage(): String = buildString {
    appendLine("Usage: tts [options] <text...> -o <output.wav>")
    appendLine("       tts [options] -f <input.txt> -o <output.wav>")
    appendLine("       echo \"<text>\" | tts [options] -o <output.wav>")
    appendLine("Offline bilingual TTS (24 kHz mono WAV): Lvdou for Chinese, Kanti Tiny for English.")
    appendLine("Flags:")
    appendLine("  -o, --out <path>       Output WAV path in workspace (required)")
    appendLine("  -f, --file <path>      Read UTF-8 text from a workspace file")
    appendLine("  -l, --lang <mode>      auto|zh|en (default: auto; mixed zh/en auto-routed)")
    appendLine("  -s, --speed <float>    Speech speed multiplier 0.5..2.0 (default: 1.0)")
    appendLine("  -v, --voice <preset>   Chinese voice preset: ${TtsVoicePreset.allCliNames} (default: lvdou)")
    appendLine("      --pitch <float>    Extra Chinese pitch shift in semitones -12..12 (default: 0)")
    appendLine("      --pinyin           Treat input as raw tone-numbered Mandarin pinyin (e.g. \"ni2 hao3\")")
    appendLine("      --seed <int>       PRNG seed for deterministic synthesis")
    appendLine("      --json             Output compact JSON: {path,durationSec,sampleRate,bytes,segments,engines}")
    append("Limits: max $MAX_TTS_INPUT_CHARS input chars per call.")
}

private suspend fun execTts(
    args: List<String>,
    stdin: String,
    cwd: String,
    shellFs: app.rho.shell.core.VirtualFs,
    workspaceFs: WorkspaceFs,
    ttsDriver: TtsToolDriver?,
): CommandResult {
    if (args.isEmpty() && stdin.isBlank()) {
        return CommandResult.ok(buildTtsUsage() + "\n")
    }
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("out", "file", "lang", "speed", "voice", "pitch", "seed"),
        shortAliases = mapOf(
            "o" to "out",
            "f" to "file",
            "l" to "lang",
            "s" to "speed",
            "v" to "voice",
        ),
        booleanFlags = setOf("help", "h", "json", "pinyin"),
    ).getOrElse {
        return CommandResult.err("tts: ${it.message}\n${buildTtsUsage()}", ShellErrorCode.INVALID_ARGS, 1)
    }

    if (parsed.wantsHelp) {
        return CommandResult.ok(buildTtsUsage() + "\n")
    }

    val driver = ttsDriver
        ?: return CommandResult.err("tts: offline TTS runtime is not available.", ShellErrorCode.IO_ERROR, 1)

    val outPathRaw = parsed.stringFlag("out")?.trim()
    if (outPathRaw.isNullOrEmpty()) {
        return CommandResult.err(
            "tts: missing required output path (-o <output.wav>).\n${buildTtsUsage()}",
            ShellErrorCode.INVALID_ARGS,
            1,
        )
    }

    val rawPinyinMode = "pinyin" in parsed.booleanFlags
    val langMode = TtsLanguageMode.parse(parsed.stringFlag("lang"))
        ?: return CommandResult.err(
            "tts: invalid --lang value '${parsed.stringFlag("lang")}' (expected auto|zh|en).",
            ShellErrorCode.INVALID_ARGS,
            1,
        )

    val speedRaw = parsed.stringFlag("speed")
    val speed = if (speedRaw != null) {
        speedRaw.toFloatOrNull()?.takeIf { it in 0.5f..2.0f }
            ?: return CommandResult.err(
                "tts: invalid --speed '$speedRaw' (expected 0.5..2.0).",
                ShellErrorCode.INVALID_ARGS,
                1,
            )
    } else {
        1.0f
    }

    val voice = TtsVoicePreset.parse(parsed.stringFlag("voice"))
        ?: return CommandResult.err(
            "tts: invalid --voice '${parsed.stringFlag("voice")}' (expected ${TtsVoicePreset.allCliNames}).",
            ShellErrorCode.INVALID_ARGS,
            1,
        )

    val pitchRaw = parsed.stringFlag("pitch")
    val extraPitch = if (pitchRaw != null) {
        pitchRaw.toFloatOrNull()?.takeIf { it in -12f..12f }
            ?: return CommandResult.err(
                "tts: invalid --pitch '$pitchRaw' (expected -12..12 semitones).",
                ShellErrorCode.INVALID_ARGS,
                1,
            )
    } else {
        0f
    }

    val seedRaw = parsed.stringFlag("seed")
    val seed = if (seedRaw != null) {
        seedRaw.toIntOrNull()
            ?: return CommandResult.err("tts: invalid --seed '$seedRaw' (expected integer).", ShellErrorCode.INVALID_ARGS, 1)
    } else {
        TtsVoiceOptions.DEFAULT_TTS_SEED
    }

    val inputFileRaw = parsed.stringFlag("file")?.trim()
    val inputText = when {
        !inputFileRaw.isNullOrEmpty() -> {
            val file = shellFs.resolve(inputFileRaw, cwd)
            if (!file.isFile) {
                return CommandResult.err("tts: input file not found: '$inputFileRaw'", ShellErrorCode.NOT_FOUND, 1)
            }
            try {
                workspaceFs.readText(shellFs.toRelativePath(file))
            } catch (e: Exception) {
                return CommandResult.err("tts: ${e.message ?: "failed to read '$inputFileRaw'"}", ShellErrorCode.IO_ERROR, 1)
            }
        }
        parsed.positionals.isNotEmpty() -> parsed.positionals.joinToString(" ")
        stdin.isNotBlank() -> stdin
        else -> {
            return CommandResult.err(
                "tts: missing input text (pass positional text, -f <file>, or stdin).",
                ShellErrorCode.INVALID_ARGS,
                1,
            )
        }
    }.trim()

    if (inputText.isEmpty()) {
        return CommandResult.err("tts: input text is empty.", ShellErrorCode.INVALID_ARGS, 1)
    }
    if (inputText.length > MAX_TTS_INPUT_CHARS) {
        return CommandResult.err(
            "tts: input text is ${inputText.length} chars, exceeding limit of $MAX_TTS_INPUT_CHARS chars per call.",
            ShellErrorCode.INVALID_ARGS,
            1,
        )
    }

    val segments = if (rawPinyinMode) {
        TtsTextSegmenter.splitPinyinLines(inputText)
    } else {
        TtsTextSegmenter.segment(inputText, langMode)
    }
    if (segments.isEmpty()) {
        return CommandResult.err("tts: no synthesizable text found in input.", ShellErrorCode.INVALID_ARGS, 1)
    }

    val voiceOptions = TtsVoiceOptions(
        speed = speed,
        extraPitchSemitones = extraPitch,
        voice = voice,
        seed = seed,
    )

    val outFile = shellFs.resolve(outPathRaw, cwd)
    val outRel = shellFs.toRelativePath(outFile)

    val synthesisResult = withContext(TTS_TOOL_DISPATCHER) {
        val renderedParts = ArrayList<Pair<ShortArray, Int>>(segments.size)
        val enginesUsed = LinkedHashSet<String>()
        for ((idx, seg) in segments.withIndex()) {
            coroutineContext.ensureActive()
            val segSeed = seed + idx * 7919
            val pcm: ShortArray? = when (seg.engine) {
                TtsEngineKind.LVDOU -> {
                    val pinyin = if (rawPinyinMode) seg.text else driver.textToPinyin(seg.text)
                    if (pinyin.isBlank()) null
                    else driver.synthesizeChinesePinyin(pinyin, voiceOptions.copy(seed = segSeed))
                }
                TtsEngineKind.KANTI -> {
                    driver.synthesizeEnglish(seg.text, voiceOptions.effectiveEnglishSpeed, segSeed)
                }
            }
            if (pcm != null && pcm.isNotEmpty()) {
                renderedParts.add(pcm to seg.pauseAfterMs)
                enginesUsed.add(seg.engine.id)
            }
        }
        val stitched = TtsAudioStitcher.stitchSegments(renderedParts, driver.sampleRate)
        Triple(stitched, renderedParts.size, enginesUsed.toList())
    }

    val (stitchedPcm, renderedCount, enginesUsed) = synthesisResult
    if (stitchedPcm.isEmpty()) {
        return CommandResult.err(
            "tts: synthesis produced no audio (check input text or --lang / --pinyin options).",
            ShellErrorCode.INVALID_ARGS,
            1,
        )
    }

    val wavBytes = TtsAudioStitcher.encodeWav16BitMono(stitchedPcm, driver.sampleRate)
    try {
        workspaceFs.writeBytes(outRel, wavBytes)
    } catch (e: Exception) {
        return CommandResult.err("tts: ${e.message ?: "failed to write '$outRel'"}", ShellErrorCode.IO_ERROR, 1)
    }

    val durationSec = ((stitchedPcm.size.toDouble() / driver.sampleRate.toDouble()) * 100.0).toInt() / 100.0
    if (parsed.wantsJson) {
        val summary = TtsSynthesisSummary(
            path = outRel,
            durationSec = durationSec,
            sampleRate = driver.sampleRate,
            bytes = wavBytes.size,
            segments = renderedCount,
            engines = enginesUsed,
        )
        return CommandResult.ok(CoreJson.Default.encodeToString(summary) + "\n")
    }

    val humanSize = WorkspaceFs.formatHumanSize(wavBytes.size.toLong())
    val durStr = String.format(Locale.US, "%.2fs", durationSec)
    val enginesLabel = enginesUsed.joinToString("+")
    return CommandResult.ok(
        "Wrote $outRel ($durStr, ${driver.sampleRate}Hz mono WAV, $humanSize, engines=$enginesLabel, segments=$renderedCount)\n",
    )
}
