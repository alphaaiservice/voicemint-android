pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "voicemint-android-sdk"

// Pure Kotlin: the protocol, the state machine and the PCM helpers (JVM unit tests).
include(":voicemint-core")

// The Android library needs the Android SDK; skip it on a plain JVM
// (`-PcoreOnly=true`, or no SDK configured) so the core still builds and tests.
val hasAndroidSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").let { it.isFile && it.readText().contains("sdk.dir") }
val coreOnly = providers.gradleProperty("coreOnly").orNull == "true"
if (hasAndroidSdk && !coreOnly) {
    include(":voicemint-android")
}
