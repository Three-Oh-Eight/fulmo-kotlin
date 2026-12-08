import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktfmt)
    alias(libs.plugins.detekt)
    `maven-publish`
}

// JitPack passes -Pversion=<tag>; local builds fall back to the default.
val publishVersion: String =
    project.version.toString().takeUnless { it == Project.DEFAULT_VERSION } ?: "0.1.0"

android {
    namespace = "io.fulmo.analytics"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        targetSdk = 36
    }

    publishing { singleVariant("release") { withSourcesJar() } }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_21) } }

ktfmt { kotlinLangStyle() }

detekt {
    buildUponDefaultConfig.set(true)
    allRules.set(false)
    config.setFrom(files("${rootProject.rootDir}/config/detekt/detekt.yml"))
    autoCorrect.set(true)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp.core)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.json.schema.validator)
}

// AGP creates the "release" software component during afterEvaluate.
afterEvaluate {
    publishing {
        publications {
            register<MavenPublication>("release") {
                from(components["release"])
                groupId = "com.github.Three-Oh-Eight"
                artifactId = "fulmo-kotlin"
                version = publishVersion

                pom {
                    name.set("Fulmo Analytics for Android")
                    description.set(
                        "Consent-aware app analytics for Fulmo, sent through laravel-fulmo.",
                    )
                    url.set("https://github.com/Three-Oh-Eight/fulmo-kotlin")
                    licenses {
                        license {
                            name.set("MIT")
                            url.set("https://opensource.org/licenses/MIT")
                        }
                    }
                }
            }
        }
    }
}
