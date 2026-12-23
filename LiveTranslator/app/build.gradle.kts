import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
}

// The speech engine is only published as a GitHub release, so it is fetched once and verified.
val sherpaVersion = "2.0.4"
val sherpaSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
val sherpaAar = layout.buildDirectory.file("sherpa/sherpa-onnx-$sherpaVersion.aar").get().asFile

fun File.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(readBytes()).joinToString("") { "%02x".format(it) }

if (!sherpaAar.exists() || sherpaAar.sha256() != sherpaSha256) {
    sherpaAar.parentFile.mkdirs()
    val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar"
    URI(url).toURL().openStream().use { input -> sherpaAar.outputStream().use(input::copyTo) }
    check(sherpaAar.sha256() == sherpaSha256) { "Checksum mismatch for $url" }
}

android {
    namespace = "com.livetranslator.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.livetranslator.app"
        minSdk = 29 // First version that can capture the sound of other apps.
        targetSdk = 37
        versionCode = 10
        versionName = "1.7.1"
        // Phones are arm64; pass -Pabi=x86_64 to build for an emulator.
        ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") }
        externalNativeBuild.cmake {
            arguments += listOf("-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release")
            // An existing checkout of the translation engine saves downloading it again.
            providers.environmentVariable("LLAMA_SOURCE_DIR").orNull?.let { arguments += "-DFETCHCONTENT_SOURCE_DIR_LLAMA=$it" }
        }
    }

    ndkVersion = "29.0.14206865"
    externalNativeBuild.cmake {
        path("src/main/cpp/CMakeLists.txt")
        version = "3.22.1+"
    }

    buildFeatures { viewBinding = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // Only the JNI library is used from Kotlin.
        jniLibs.excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
    }

    buildTypes {
        release {
            // Installable without a private key. Use your own signing key before distributing widely.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    implementation(files(sherpaAar))
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.fragment:fragment-ktx:1.8.9")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.google.android.material:material:1.13.0")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

tasks.withType<Test>().configureEach {
    // Set SPEECH_TEST_DIR to also run the recognition test with the real models; see README.md.
    val dir = providers.environmentVariable("SPEECH_TEST_DIR").orNull
    if (dir != null) {
        environment("SPEECH_TEST_DIR", dir)
        systemProperty("java.library.path", "$dir/lib")
        maxHeapSize = "2g"
    }
    // Set LOCAL_MODEL_TEST_DIR to also run the translation test with the real model; see README.md.
    providers.environmentVariable("LOCAL_MODEL_TEST_DIR").orNull?.let { environment("LOCAL_MODEL_TEST_DIR", it) }
}
