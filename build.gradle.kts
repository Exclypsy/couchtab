plugins {
    alias(libs.plugins.android.application) apply false
    // AGP 9 compiles Kotlin itself; declaring the plugin here only raises the Kotlin version it uses.
    alias(libs.plugins.kotlin.android) apply false
}
