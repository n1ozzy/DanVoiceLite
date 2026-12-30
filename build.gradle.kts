import java.net.URI
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    id("com.chaquo.python") version "17.2.0"
    id("com.android.application") version "8.13.0"
    id("org.jetbrains.kotlin.android") version "2.0.21"
}

// A Git checkout needs the same build inputs as the complete project ZIP.
// Only restore absent directories. The app itself never downloads anything.
val missingInputs = listOf("local/assets/models", "local/libs", "local/omni").filterNot { file(it).exists() }
if (missingInputs.isNotEmpty()) {
    val url = "https://github.com/n1ozzy/DanVoiceLite/releases/download/v0.6/Voice-Lite-0.6-project.zip"
    check(!gradle.startParameter.isOffline) { "Missing $missingInputs. Open the complete project ZIP from $url or build online once." }
    logger.lifecycle("DAN Voice Lite is downloading the 1.2 GB build archive for $missingInputs")
    val temp = Files.createTempDirectory(file("local").toPath(), ".inputs-").toFile()
    try {
        val archive = temp.resolve("project.zip")
        val hash = MessageDigest.getInstance("SHA-256")
        val connection = URI(url).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 90_000
        }
        DigestInputStream(connection.getInputStream().buffered(), hash).use { input ->
            archive.outputStream().use { input.copyTo(it) }
        }
        check(HexFormat.of().formatHex(hash.digest()) == "2b9d63be1aa96bd86c4881769473c631f77528611f27e0cafdf1e50e9147322c") {
            "The project archive failed SHA-256 verification. No files were installed."
        }
        copy {
            from(zipTree(archive))
            missingInputs.forEach { include("DanVoiceLite/$it/**") }
            into(temp)
        }
        missingInputs.forEach { Files.move(temp.resolve("DanVoiceLite/$it").toPath(), file(it).toPath()) }
    } finally {
        temp.deleteRecursively()
    }
}

android {
    namespace = "pl.dan.lite"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "pl.dan.lite"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "0.6"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake {
            arguments += listOf("-DANDROID_STL=c++_static", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
        } }
    }
    sourceSets["main"].assets.srcDir("local/assets")
    sourceSets["main"].jniLibs.srcDir("local/libs")
    androidResources { noCompress += listOf("gguf", "ort", "rvq", "txt") }
    externalNativeBuild { cmake { path = file("native/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
chaquopy { defaultConfig { version = "3.12" } }
