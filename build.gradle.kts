plugins {
    alias(libs.plugins.android.application) apply false
    // AGP has built-in Kotlin support. Declaring the plugin here only selects the Kotlin version.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
