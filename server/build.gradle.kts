import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktor)
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        freeCompilerArgs.add("-Xjdk-release=21")
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
    }
}

application {
    mainClass.set("dev.spendingtracker.server.ApplicationKt")
}

dependencies {
    implementation(project(":shared"))
    // The MCP tools, served over HTTP at /api/mcp (see mcp/README.md).
    implementation(project(":mcp"))
    implementation(libs.mcp.kotlin.sdk.server)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.rate.limit)
    implementation(libs.ktor.server.forwarded.header)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.java)
    // For product pages: it lets the address a name resolves to be checked as it connects.
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.openapi)
    implementation(libs.ktor.swagger.ui)
    implementation(libs.schema.kenerator.core)
    implementation(libs.schema.kenerator.swagger)

    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.exposed.kotlin.datetime)
    implementation(libs.argon2)
    implementation(libs.flyway.core)
    implementation(libs.flyway.postgresql)
    implementation(libs.postgresql)
    implementation(libs.hikari)
    implementation(libs.logback)
    implementation(libs.angus.mail)
    implementation(libs.jsoup)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.greenmail)
}

// The root .env (gitignored, local secrets such as the GoCardless keys) and .env.local (gitignored, this checkout's
// ports and database from scripts/dev.sh setup, winning over .env) are loaded into the server's environment;
// variables already set win over both.
tasks.named<JavaExec>("run") {
    val fromFiles = linkedMapOf<String, String>()
    for (name in listOf(".env", ".env.local")) {
        val envFile = rootProject.file(name)
        if (!envFile.isFile) continue
        envFile.readLines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .forEach { line ->
                val key = line.substringBefore("=").removePrefix("export ").trim()
                val value = line.substringAfter("=").trim().removeSurrounding("\"").removeSurrounding("'")
                if (key.isNotEmpty()) fromFiles[key] = value
            }
    }
    fromFiles.forEach { (key, value) -> if (System.getenv(key) == null) environment(key, value) }
}

tasks.test {
    useJUnitPlatform()
}
