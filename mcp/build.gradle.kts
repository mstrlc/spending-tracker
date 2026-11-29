import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        freeCompilerArgs.add("-Xjdk-release=21")
    }
}

application {
    mainClass.set("dev.spendingtracker.mcp.MainKt")
    applicationName = "spending-tracker-mcp"
}

dependencies {
    // The API models and the client the mobile apps use: this server is just another client of the API.
    implementation(project(":shared"))
    implementation(libs.mcp.kotlin.sdk.server)
    // stdout carries the protocol, so logs go to stderr (slf4j-simple's default).
    runtimeOnly(libs.slf4j.simple)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
}

tasks.test {
    useJUnitPlatform()
}
