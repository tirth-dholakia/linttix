// AGP 9 compiles Kotlin itself (built-in Kotlin). Do not apply
// org.jetbrains.kotlin.android here; the Compose plugin pins KGP.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
