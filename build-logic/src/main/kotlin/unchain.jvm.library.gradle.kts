// Pure Kotlin modules: no Android dependency, unit-testable on the JVM in seconds.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_21) }
}

val libs = the<VersionCatalogsExtension>().named("libs")

dependencies {
    add("implementation", libs.findLibrary("coroutines-core").get())
    add("implementation", libs.findLibrary("serialization-json").get())
    add("testImplementation", libs.findLibrary("junit").get())
    add("testImplementation", libs.findLibrary("coroutines-test").get())
}

tasks.withType<Test>().configureEach {
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
