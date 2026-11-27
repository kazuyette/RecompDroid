import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Single source of truth for the version: the VERSION file at the project root (MAJ.MIN.PAT).
val appVersion = rootProject.file("VERSION").readText().trim()
val (vMaj, vMin, vPat) = appVersion.split(".").map { it.toInt() }

android {
    namespace = "org.recompdroid.app"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "org.recompdroid.app"
        minSdk = 26
        targetSdk = 35
        versionCode = vMaj * 10000 + vMin * 100 + vPat
        versionName = appVersion
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DRD_VERSION=$appVersion")
                // Optional game modules built from the decomp projects (absolute paths, see README).
                listOf("scudDir" to "SCUD_DIR", "scudRecompDir" to "SCUD_RECOMP_DIR", "simdeDir" to "SIMDE_DIR", "kitDir" to "KIT_DIR",
                       "dt2Dir" to "DT2_DIR", "dt2RecompDir" to "DT2_RECOMP_DIR", "lm24Dir" to "LM24_DIR", "lm24RecompDir" to "LM24_RECOMP_DIR", "lwDir" to "LW_DIR", "lwRecompDir" to "LW_RECOMP_DIR", "vf3Dir" to "VF3_DIR", "vf3RecompDir" to "VF3_RECOMP_DIR", "vrDir" to "VR_DIR", "hng64Dir" to "HNG64_DIR",
                       "senjinDir" to "SENJIN_DIR", "senjinGenDir" to "SENJIN_GEN_DIR", "senjinFfmpegDir" to "SENJIN_FFMPEG_DIR",
                       "senjinFreetypeDir" to "SENJIN_FREETYPE_DIR")
                    .forEach { (prop, def) -> findProperty(prop)?.let { arguments += "-D$def=$it" } }
            }
        }
    }

    // Signing: your own key, described in keystore.properties next to this project (never in git):
    //   storeFile=<path to your .jks>  storePassword=...  keyAlias=...  keyPassword=...
    // Without that file the build is signed with Android's debug key (fine for trying it out).
    val keyProps = Properties().apply {
        rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    signingConfigs {
        if (keyProps.getProperty("storeFile") != null) create("own") {
            storeFile = rootProject.file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }
    val signing = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug")
    buildTypes {
        debug { signingConfig = signing }
        release {
            isMinifyEnabled = false
            signingConfig = signing
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Modules are discovered by listing nativeLibraryDir, so libs must be extracted.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Game modules are built here but shipped in .rdpack files made by each game's PC launcher
            // (tools/make_rdpack.py), never inside the app: only the test module stays built in.
            excludes += listOf("**/librd_scudrace.so", "**/librd_daytona2.so", "**/librd_lemans24.so", "**/librd_vf3.so", "**/librd_virtuaracing.so")
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
}
