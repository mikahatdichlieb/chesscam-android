# LiteRT's AiPackModelProvider, for models delivered as Play AI packs, refers to Play libraries the app leaves out (see
# build.gradle.kts). The app loads its model from its assets, so that class is never used.
-dontwarn com.google.android.play.core.**
-dontwarn com.google.android.gms.**

# Jetpack WindowManager's extensions are the phone maker's, on the phone; one of the Play libraries above used to hide
# these warnings
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**
