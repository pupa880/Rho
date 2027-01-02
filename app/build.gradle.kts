import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

val releaseKeystoreFile = keystoreProps.getProperty("storeFile")
    ?.let { rootProject.file(it) }
    ?.takeIf { it.isFile }
val hasReleaseKeystore = releaseKeystoreFile != null &&
    !keystoreProps.getProperty("storePassword").isNullOrEmpty()

android {
    namespace = "app.rho"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "app.rho"
        minSdk = 26
        targetSdk = 36
        versionCode = 9
        versionName = "0.4.2"
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Uses the dedicated release keystore when keystore.properties is present,
            // otherwise falls back to debug signing so CI and keyless machines still build.
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            // Sign debug builds with the same release key (when available) so debug and
            // release APKs can be swapped on device without signature conflicts.
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_compiler_config.conf"))
}

dependencies {
    implementation(project(":shell-core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.mcp.kotlin.sdk.client)
    implementation(libs.androidsvg)
    implementation(libs.jlatexmath)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.markdown.renderer.code)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.gif)
    implementation(libs.coil.svg)
    implementation(libs.highlights)
    implementation(libs.quickjs.kt)
    implementation(libs.zxing.core)
    implementation(libs.bcrypt)
    implementation(libs.pdfbox.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)
    implementation(libs.androidx.work.runtime.ktx)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.quickjs.kt.jvm)
}

tasks.register<Exec>("syncLucideIcons") {
    group = "rho"
    description = "Download pinned Lucide SVGs and regenerate Compose ImageVectors in LucideVectors.kt."
    workingDir = rootProject.projectDir
    commandLine("python3", "scripts/sync_lucide_icons.py")
}

tasks.register<Exec>("syncBrandIcons") {
    group = "rho"
    description = "Download official LobeHub AI vendor SVGs and convert to Android VectorDrawables."
    workingDir = rootProject.projectDir
    commandLine("python3", "scripts/sync_brand_icons.py")
}

tasks.register<Exec>("syncMissingBrandIcons") {
    group = "rho"
    description = "Download only missing vendor icons before resource packaging (offline-safe when already checked in)."
    workingDir = rootProject.projectDir
    commandLine("python3", "scripts/sync_brand_icons.py", "--if-missing")
}

