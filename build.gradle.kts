plugins {
    id("com.chaquo.python") version "17.2.0"
    id("com.android.application") version "8.13.0"
    id("org.jetbrains.kotlin.android") version "2.0.21"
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
