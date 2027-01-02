package app.rho.core.protocol.tools

const val TTS_SAMPLE_RATE: Int = 24_000

enum class TtsLanguageMode(val cliName: String) {
    AUTO("auto"),
    ZH("zh"),
    EN("en");

    companion object {
        fun parse(raw: String?): TtsLanguageMode? = when (raw?.trim()?.lowercase()) {
            null, "", "auto" -> AUTO
            "zh", "zh-cn", "cn", "chinese" -> ZH
            "en", "en-us", "english" -> EN
            else -> null
        }
    }
}

enum class TtsEngineKind(val id: String) {
    LVDOU("lvdou"),
    KANTI("kanti"),
}

/**
 * Chinese Lvdou voice presets matching `lvdou-tts/web/js/engine.js`.
 */
enum class TtsVoicePreset(
    val cliName: String,
    val pitchSemitones: Float = 0f,
    val pitchRange: Float = 1f,
    val tractScale: Float = 1f,
    val speedScale: Float = 1f,
    val cordGain: Float = 1f,
    val airGain: Float = 1f,
    val shakeSemitones: Float = 0f,
) {
    LVDOU("lvdou"),
    ROBOT("robot", pitchRange = 0f),
    CHILD("child", pitchSemitones = 6.5f, tractScale = 1.2f),
    UNCLE("uncle", pitchSemitones = -10f, tractScale = 0.84f),
    ELF("elf", pitchSemitones = 12f, tractScale = 1.38f, speedScale = 1.2f),
    DRAMA("drama", pitchSemitones = 1f, pitchRange = 2f, speedScale = 0.95f),
    COLD("cold", pitchSemitones = 2f, airGain = 1.6f, speedScale = 0.9f, shakeSemitones = 1.6f);

    companion object {
        fun parse(raw: String?): TtsVoicePreset? {
            if (raw.isNullOrBlank()) return LVDOU
            val key = raw.trim().lowercase()
            return entries.firstOrNull { it.cliName == key }
        }

        val allCliNames: String
            get() = entries.joinToString("|") { it.cliName }
    }
}

data class TtsVoiceOptions(
    val speed: Float = 1.0f,
    val extraPitchSemitones: Float = 0f,
    val voice: TtsVoicePreset = TtsVoicePreset.LVDOU,
    val seed: Int = DEFAULT_TTS_SEED,
) {
    val effectiveChineseSpeed: Float
        get() = (speed * voice.speedScale).coerceIn(0.5f, 2.0f)

    val effectiveChinesePitch: Float
        get() = (voice.pitchSemitones + extraPitchSemitones).coerceIn(-18f, 18f)

    val effectiveEnglishSpeed: Float
        get() = speed.coerceIn(0.5f, 2.0f)

    companion object {
        const val DEFAULT_TTS_SEED: Int = 0x5EED1234
    }
}

/**
 * Platform-agnostic offline bilingual TTS driver so `core/protocol` stays decoupled from
 * Android JNI/AssetManager classes and remains fully unit-testable on the JVM.
 */
interface TtsToolDriver {
    val sampleRate: Int get() = TTS_SAMPLE_RATE

    /** Converts Mandarin Chinese text to tone-numbered pinyin accepted by [synthesizeChinesePinyin]. */
    fun textToPinyin(text: String): String

    /** Synthesizes tone-numbered Mandarin pinyin into 24 kHz mono 16-bit PCM samples. */
    fun synthesizeChinesePinyin(pinyin: String, options: TtsVoiceOptions): ShortArray?

    /** Synthesizes English text into 24 kHz mono 16-bit PCM samples. */
    fun synthesizeEnglish(text: String, speed: Float, seed: Int): ShortArray?
}
