import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The recorder's logic, ported from @chesscam/recorder: chess rules, PGN, board fitting, cropping and move tracking.
// Plain Kotlin, so its tests run on the JVM without a phone.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
}

dependencies {
    testImplementation(libs.junit)
}
