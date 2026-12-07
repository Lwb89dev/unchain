// Plugin versions come from the version catalog. They are declared on the root classpath because
// Chaquopy looks for the Android Gradle plugin there.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath(libs.agp.gradle)
        classpath(libs.kotlin.gradle)
        classpath(libs.compose.compiler.gradle)
        classpath(libs.serialization.gradle)
        classpath(libs.ksp.gradle)
        classpath(libs.chaquopy.gradle)
    }
}

// `./gradlew unitTests`: everything that runs without a device. The plain `test` task would also
// compile every variant of the app, which has only device tests.
tasks.register("unitTests") {
    group = "verification"
    description = "Runs the unit and integration tests of every module."
    dependsOn(
        provider {
            subprojects.filter { it.path != ":app" }.mapNotNull {
                it.tasks.findByName("testDebugUnitTest") ?: it.tasks.findByName("test")
            }
        },
    )
}
