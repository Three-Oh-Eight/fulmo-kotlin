// Root build file: declares plugins once so their versions resolve from the version catalog.
plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ktfmt) apply false
    alias(libs.plugins.detekt) apply false
}

tasks.register("clean", Delete::class) { delete(rootProject.layout.buildDirectory) }
