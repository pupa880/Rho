package app.rho.platform

import android.content.Context
import app.rho.core.protocol.tools.TtsToolDriver
import app.rho.core.protocol.tools.TtsVoiceOptions

/**
 * Android [TtsToolDriver] backed by `librho_tts.so` and bundled model assets (`assets/tts/`).
 * Models are loaded lazily on first synthesis call so app cold-start incurs zero I/O or memory cost.
 */
internal class AndroidTtsToolDriver(
    context: Context,
) : TtsToolDriver {
    private val appContext = context.applicationContext
    private val initLock = Any()

    @Volatile
    private var chineseReady: Boolean = false

    @Volatile
    private var englishReady: Boolean = false

    private fun ensureChineseReady(): Boolean {
        if (chineseReady) return true
        if (!NativeTtsBridge.ensureLibraryLoaded()) return false
        synchronized(initLock) {
            if (chineseReady) return true
            val ok = runCatching {
                val lvdouBytes = appContext.assets.open(ASSET_LVDOU_MODEL).use { it.readBytes() }
                val g2pBytes = appContext.assets.open(ASSET_G2P_MODEL).use { it.readBytes() }
                NativeTtsBridge.nativeInitChinese(lvdouBytes, g2pBytes)
            }.getOrDefault(false)
            chineseReady = ok
            return ok
        }
    }

    private fun ensureEnglishReady(): Boolean {
        if (englishReady) return true
        if (!NativeTtsBridge.ensureLibraryLoaded()) return false
        synchronized(initLock) {
            if (englishReady) return true
            val ok = runCatching { NativeTtsBridge.nativeInitEnglish() }.getOrDefault(false)
            englishReady = ok
            return ok
        }
    }

    override fun textToPinyin(text: String): String {
        if (text.isBlank() || !ensureChineseReady()) return ""
        return NativeTtsBridge.nativeTextToPinyin(text)
    }

    override fun synthesizeChinesePinyin(pinyin: String, options: TtsVoiceOptions): ShortArray? {
        if (pinyin.isBlank() || !ensureChineseReady()) return null
        val preset = options.voice
        return NativeTtsBridge.nativeSynthesizeChinesePinyin(
            pinyin = pinyin,
            speed = options.effectiveChineseSpeed,
            pitchSemitones = options.effectiveChinesePitch,
            pitchRange = preset.pitchRange,
            tractScale = preset.tractScale,
            cordGain = preset.cordGain,
            airGain = preset.airGain,
            shakeSemitones = preset.shakeSemitones,
            seed = options.seed,
        )
    }

    override fun synthesizeEnglish(text: String, speed: Float, seed: Int): ShortArray? {
        if (text.isBlank() || !ensureEnglishReady()) return null
        return NativeTtsBridge.nativeSynthesizeEnglish(
            text = text,
            speed = speed.coerceIn(0.5f, 2.0f),
            seed = seed,
        )
    }

    private companion object {
        const val ASSET_LVDOU_MODEL = "tts/lvdou-89kb.lvd"
        const val ASSET_G2P_MODEL = "tts/zhima-g2p-10kb.zg2u"
    }
}
