plugins {
    alias(libs.plugins.android.application) apply false
    // Only sets the Kotlin version for AGP's built-in Kotlin support
    alias(libs.plugins.kotlin.android) apply false
}
