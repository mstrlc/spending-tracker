import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    // Android target via the Android-KMP library plugin (AGP 9+ no longer composes with com.android.library).
    alias(libs.plugins.android.kmp.library)
    // Swift-friendly framework API: suspend functions become async, enums and sealed types become Swift enums.
    alias(libs.plugins.skie)
}

/**
 * The iOS targets need a full Xcode, so they exist only where one is selected (`xcode-select`, or DEVELOPER_DIR, which
 * Xcode itself sets when it runs Gradle). Everywhere else (Linux CI, the server's Docker build, a Mac with only the
 * command line tools) the build is the same as without them.
 */
val iosEnabled = System.getProperty("os.name").startsWith("Mac") &&
    providers.environmentVariable("DEVELOPER_DIR")
        .orElse(providers.exec { commandLine("xcode-select", "-p"); isIgnoreExitValue = true }.standardOutput.asText)
        .get().trim().let { it.isNotEmpty() && !it.endsWith("CommandLineTools") }

skie {
    // No usage reports to Touchlab from this project's builds.
    analytics { enabled.set(false) }
}

kotlin {
    androidLibrary {
        namespace = "dev.spendingtracker.shared"
        // OkHttp 5.x (via ktor-client-okhttp) requires compileSdk 37.
        compileSdk = 37
        minSdk = 26
        // Run commonTest on the Android target too (host tests), so :shared:allTests covers it.
        withHostTestBuilder {}
    }

    // The iOS app (ios/) links this framework; its Xcode build runs :shared:embedAndSignAppleFrameworkForXcode.
    if (iosEnabled) {
        listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
            target.binaries.framework {
                baseName = "Shared"
                isStatic = true
                binaryOption("bundleId", "dev.spendingtracker.shared")
            }
        }
    }

    // commonMain stays free of JVM-only APIs, so it compiles for iOS as it is.
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
            freeCompilerArgs.add("-Xjdk-release=21")
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.datetime)
            api(libs.kotlinx.coroutines.core)
            api(libs.ktor.client.core)
            api(libs.ktor.client.content.negotiation)
            api(libs.ktor.serialization.kotlinx.json)
        }
        jvmMain.dependencies {
            implementation(libs.ktor.client.java)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        if (iosEnabled) {
            iosMain.dependencies {
                implementation(libs.ktor.client.darwin)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
    }
}
