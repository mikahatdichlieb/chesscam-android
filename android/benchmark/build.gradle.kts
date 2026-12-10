// Measures the piece model on a phone with the LiteRT runtime the app uses: time per run for each accelerator, and
// the probabilities it gives on the test crops, to compare with the desktop (tools/model_tools.py device-compare).
// The models and test crops come from tools/.cache (tools/model_tools.py fetch, variants and device-inputs), as their
// licences keep them out of the repo, so this module is for local checks only.
plugins {
    alias(libs.plugins.android.application)
}

val cache = rootProject.file("../tools/.cache")

android {
    namespace = "io.github.mikahatdichlieb.chesscam.benchmark"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.mikahatdichlieb.chesscam.benchmark"
        // A developer tool, so it can use the thermal status (API 29); the app itself keeps minSdk 26
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    sourceSets["main"].assets.directories += listOf("models", "device").map { cache.resolve(it).path }
    // Stored uncompressed, so LiteRT maps the models straight from the APK
    androidResources.noCompress += "tflite"
}

dependencies {
    implementation(libs.litert)
    implementation(libs.litert.gpu)
}
