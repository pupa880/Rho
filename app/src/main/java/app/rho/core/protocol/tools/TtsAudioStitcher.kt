package app.rho.core.protocol.tools

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 24 kHz mono 16-bit PCM post-processing for bilingual TTS:
 * trims excessive edge silence, aligns loudness across engines (Lvdou & Kanti),
 * applies short anti-click fades, stitches segments with natural pauses, and encodes WAV.
 */
object TtsAudioStitcher {
    private const val SILENCE_THRESHOLD_PCM = 180
    private const val TARGET_ACTIVE_RMS = 0.175
    private const val HOP_SAMPLES = 256
    private const val TRIM_PAD_MS = 18
    private const val EDGE_FADE_MS = 5
    private const val TAIL_SILENCE_MS = 40

    fun trimSilence(
        pcm: ShortArray,
        sampleRate: Int = TTS_SAMPLE_RATE,
        padMs: Int = TRIM_PAD_MS,
    ): ShortArray {
        if (pcm.isEmpty()) return pcm
        var first = 0
        while (first < pcm.size && abs(pcm[first].toInt()) < SILENCE_THRESHOLD_PCM) first++
        if (first >= pcm.size) return ShortArray(0)
        var last = pcm.size - 1
        while (last > first && abs(pcm[last].toInt()) < SILENCE_THRESHOLD_PCM) last--

        val pad = ((sampleRate.toLong() * padMs) / 1000L).toInt().coerceAtLeast(0)
        val start = (first - pad).coerceAtLeast(0)
        val end = (last + 1 + pad).coerceAtMost(pcm.size)
        return pcm.copyOfRange(start, end)
    }

    /**
     * Active-frame RMS normalization with soft `tanh` limiting so Chinese (Lvdou) and
     * English (Kanti) segments blend at consistent perceived loudness.
     */
    fun normalizeLoudness(
        pcm: ShortArray,
        targetRms: Double = TARGET_ACTIVE_RMS,
    ): ShortArray {
        if (pcm.isEmpty()) return pcm
        val frameCount = pcm.size / HOP_SAMPLES
        if (frameCount <= 0) return pcm.copyOf()

        val energies = DoubleArray(frameCount)
        var maxEnergy = 0.0
        for (f in 0 until frameCount) {
            val base = f * HOP_SAMPLES
            var sumSq = 0.0
            for (i in 0 until HOP_SAMPLES) {
                val v = pcm[base + i] / 32768.0
                sumSq += v * v
            }
            val e = sumSq / HOP_SAMPLES
            energies[f] = e
            if (e > maxEnergy) maxEnergy = e
        }
        if (maxEnergy < 1e-8) return pcm.copyOf()

        val gate = maxEnergy * 0.01
        var activeSum = 0.0
        var activeCount = 0
        for (e in energies) {
            if (e > gate) {
                activeSum += e
                activeCount++
            }
        }
        val activeRms = sqrt(activeSum / activeCount.coerceAtLeast(1))
        if (activeRms < 1e-5) return pcm.copyOf()

        val gain = (targetRms / activeRms).coerceIn(0.25, 4.0)
        val out = ShortArray(pcm.size)
        for (i in pcm.indices) {
            val scaled = (pcm[i] / 32768.0) * gain
            val soft = tanh(scaled).coerceIn(-1.0, 1.0)
            out[i] = (soft * 32767.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    fun applyEdgeFades(
        pcm: ShortArray,
        sampleRate: Int = TTS_SAMPLE_RATE,
        fadeMs: Int = EDGE_FADE_MS,
    ) {
        val fadeSamples = ((sampleRate.toLong() * fadeMs) / 1000L).toInt().coerceAtMost(pcm.size / 2)
        if (fadeSamples <= 1) return
        for (i in 0 until fadeSamples) {
            val factor = i.toDouble() / fadeSamples.toDouble()
            pcm[i] = (pcm[i] * factor).roundToInt().toShort()
            val tailIdx = pcm.size - 1 - i
            pcm[tailIdx] = (pcm[tailIdx] * factor).roundToInt().toShort()
        }
    }

    fun stitchSegments(
        segments: List<Pair<ShortArray, Int>>,
        sampleRate: Int = TTS_SAMPLE_RATE,
    ): ShortArray {
        val processed = ArrayList<Pair<ShortArray, Int>>(segments.size)
        for ((raw, pauseMs) in segments) {
            val trimmed = trimSilence(raw, sampleRate)
            if (trimmed.isEmpty()) continue
            val normalized = normalizeLoudness(trimmed)
            applyEdgeFades(normalized, sampleRate)
            processed.add(normalized to pauseMs.coerceAtLeast(0))
        }
        if (processed.isEmpty()) return ShortArray(0)

        val tailSilence = ((sampleRate.toLong() * TAIL_SILENCE_MS) / 1000L).toInt()
        var totalSamples = tailSilence
        for ((idx, pair) in processed.withIndex()) {
            totalSamples += pair.first.size
            if (idx < processed.lastIndex) {
                totalSamples += ((sampleRate.toLong() * pair.second) / 1000L).toInt()
            }
        }

        val out = ShortArray(totalSamples)
        var cursor = 0
        for ((idx, pair) in processed.withIndex()) {
            val samples = pair.first
            samples.copyInto(out, destinationOffset = cursor)
            cursor += samples.size
            if (idx < processed.lastIndex) {
                cursor += ((sampleRate.toLong() * pair.second) / 1000L).toInt()
            }
        }
        return out
    }

    fun encodeWav16BitMono(
        pcm: ShortArray,
        sampleRate: Int = TTS_SAMPLE_RATE,
    ): ByteArray {
        val dataBytes = pcm.size * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        fun writeAscii(s: String) {
            for (ch in s) out.write(ch.code)
        }
        fun writeLe32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeLe16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        writeAscii("RIFF")
        writeLe32(36 + dataBytes)
        writeAscii("WAVEfmt ")
        writeLe32(16)              // PCM fmt chunk size
        writeLe16(1)               // PCM format
        writeLe16(1)               // Mono
        writeLe32(sampleRate)
        writeLe32(sampleRate * 2)  // Byte rate
        writeLe16(2)               // Block align
        writeLe16(16)              // Bits per sample
        writeAscii("data")
        writeLe32(dataBytes)

        for (s in pcm) {
            val v = s.toInt()
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        return out.toByteArray()
    }
}
