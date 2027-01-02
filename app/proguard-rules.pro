# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.rho.core.model.**$$serializer { *; }
-keep,includedescriptorclasses class app.rho.core.protocol.**$$serializer { *; }
-keepclassmembers class app.rho.core.model.** {
    *** Companion;
}
-keepclasseswithmembers class app.rho.core.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class app.rho.core.protocol.** {
    *** Companion;
}
-keepclasseswithmembers class app.rho.core.protocol.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class **
-keepclasseswithmembers class <1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# JLaTeXMath uses reflection heavily for TeX macros, atoms, fonts, and XML definitions
-keep class ru.noties.jlatexmath.** { *; }
-keep class org.scilab.forge.jlatexmath.** { *; }
-dontwarn ru.noties.jlatexmath.**
-dontwarn org.scilab.forge.jlatexmath.**
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn javax.imageio.**

# AndroidSVG
-keep class com.caverock.androidsvg.** { *; }
-dontwarn com.caverock.androidsvg.**

# OkHttp / Okio optional JVM/Conscrypt/BouncyCastle integrations
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Highlights & IntelliJ Markdown
-dontwarn dev.snipme.highlights.**
-dontwarn org.intellij.markdown.**

# QuickJS-kt JNI bindings and callbacks
-keep class com.dokar.quickjs.** { *; }
-dontwarn com.dokar.quickjs.**

# Native offline TTS JNI bridge (Lvdou + Zhima G2P + Kanti Tiny)
-keep class app.rho.platform.NativeTtsBridge { *; }

# PdfBox-Android optional JPEG2000 decoder (unused; page rendering uses Android PdfRenderer)
-dontwarn com.gemalto.jp2.**

# Official MCP Kotlin SDK + Ktor Client + SLF4J / kotlin-logging
-keep,includedescriptorclasses class io.modelcontextprotocol.kotlin.sdk.types.**$$serializer { *; }
-keepclassmembers class io.modelcontextprotocol.kotlin.sdk.types.** {
    *** Companion;
}
-keepclasseswithmembers class io.modelcontextprotocol.kotlin.sdk.types.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn io.ktor.**
-dontwarn io.modelcontextprotocol.**
-dontwarn io.github.oshai.kotlinlogging.**
-dontwarn org.slf4j.**
-dontwarn java.lang.invoke.**
