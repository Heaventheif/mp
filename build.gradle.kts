plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false

    alias(libs.plugins.kotlin.jvm) apply false

    alias(libs.plugins.android.library) apply false

}

// Fails on forbidden module dependencies / cycles; scope is documented in tools/check_architecture.py.
tasks.register<Exec>("checkArchitecture") {
    group = "verification"
    description = "Verifies the module dependency direction (see documents/ARCHITECTURE.md)."
    commandLine("python3", "tools/check_architecture.py")
}
