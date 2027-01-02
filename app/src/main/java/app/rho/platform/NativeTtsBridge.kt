package app.rho.platform

/**
 * Low-level JNI bridge to `librho_tts.so` (Lvdou Chinese TTS + Zhima G2P + Kanti Tiny English TTS).
 * Kept intact by ProGuard rules (`-keep class app.rho.platform.NativeTtsBridge { *; }`).
 */
internal object NativeTtsBridge {
    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var loadAttempted: Boolean = false

    fun ensureLibraryLoaded(): Boolean {
        if (loaded) return true
        if (loadAttempted) return false
        synchronized(this) {
            if (loaded) return true
            if (loadAttempted) return false
            loadAttempted = true
            loaded = runCatching {
                System.loadLibrary("rho_tts")
                true
            }.getOrDefault(false)
            return loaded
        }
    }

    @JvmStatic
    external fun nativeInitChinese(lvdouBytes: ByteArray, g2pBytes: ByteArray): Boolean

    @JvmStatic
    external fun nativeInitEnglish(): Boolean

    @JvmStatic
    external fun nativeTextToPinyin(text: String): String

    /**
     * Synthesizes Chinese pinyin using Lvdou. [voiceParams] packs 7 floats in order:
     * `[speed, pitchSemitones, pitchRange, tractScale, cordGain, airGain, shakeSemitones]`.
     */
    @JvmStatic
    external fun nativeSynthesizeChinesePinyin(
        pinyin: String,
        voiceParams: FloatArray,
        seed: Int,
    ): ShortArray?

    @JvmStatic
    external fun nativeSynthesizeEnglish(
        text: String,
        speed: Float,
        seed: Int,
    ): ShortArray?
}
