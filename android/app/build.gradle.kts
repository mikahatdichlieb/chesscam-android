import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.mikahatdichlieb.chesscam"
    // The AndroidX libraries ask for 37; the app still targets 36
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.mikahatdichlieb.chesscam"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // The release key, named in ~/.gradle/gradle.properties (see the README), never in the repository
    providers.gradleProperty("chesscamAndroid.storeFile").orNull?.let { path ->
        signingConfigs.create("release") {
            storeFile = file(path)
            storePassword = providers.gradleProperty("chesscamAndroid.storePassword").get()
            keyAlias = providers.gradleProperty("chesscamAndroid.keyAlias").get()
            // A PKCS12 key store has one password for the store and its key
            keyPassword = storePassword
        }
    }

    buildTypes {
        // The emulator too, for debugging
        debug {
            ndk { abiFilters += "x86_64" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the release key, as when building from source elsewhere, the debug key signs it, for testing only
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
    // Stored uncompressed, so LiteRT maps the model straight from the APK
    androidResources.noCompress += "tflite"
}

// Fetches the model named in model.json (the same pinned commit and SHA-256 as the web build) with its LICENSE and
// NOTICE, into generated assets: the model's licence (PolyForm Noncommercial) keeps it out of the repository
abstract class FetchModel : DefaultTask() {
    @get:InputFile
    abstract val modelJson: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun fetch() {
        val info = Regex("\"(\\w+)\"\\s*:\\s*\"([^\"]*)\"").findAll(modelJson.get().asFile.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
        val file = info.getValue("file")
        val dir = outputDir.get().dir("model").asFile.apply { deleteRecursively(); mkdirs() }
        val base = "https://huggingface.co/${info.getValue("repo")}/resolve/${info.getValue("commit")}"
        for (name in listOf(file, "LICENSE", "NOTICE")) {
            URI("$base/$name").toURL().openStream().use { input -> dir.resolve(name).outputStream().use(input::copyTo) }
        }
        val sha256 = MessageDigest.getInstance("SHA-256").digest(dir.resolve(file).readBytes())
            .joinToString("") { "%02x".format(it) }
        check(sha256 == info.getValue("sha256")) { "$file has SHA-256 $sha256, not ${info["sha256"]} as model.json says" }
    }
}

val fetchModel = tasks.register<FetchModel>("fetchModel") {
    modelJson = rootProject.file("../model.json")
    outputDir = layout.buildDirectory.dir("generated/model")
}

// Ships the repository's licence (AGPL-3.0) in the app, as the licence asks, without a second copy in the repository
abstract class CopyLicence : DefaultTask() {
    @get:InputFile
    abstract val licence: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        licence.get().asFile.copyTo(outputDir.get().file("licenses/AGPL-3.0.txt").asFile, overwrite = true)
    }
}

val copyLicence = tasks.register<CopyLicence>("copyLicence") {
    licence = rootProject.file("../LICENSE.md")
    outputDir = layout.buildDirectory.dir("generated/licence")
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(fetchModel, FetchModel::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(copyLicence, CopyLicence::outputDir)
    }
}

// LiteRT asks for Play's AI pack delivery, only for models downloaded as Play AI packs: it brings Google Play services
// client libraries (not open source) and WorkManager, whose start-up database crashed the shrunk release build. The
// app's model is in its assets, so it is left out (see proguard-rules.pro).
configurations.configureEach {
    exclude(group = "com.google.android.play", module = "ai-delivery")
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.litert)
    implementation(libs.litert.gpu)
}
