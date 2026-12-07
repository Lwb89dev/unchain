import com.android.build.api.dsl.LibraryExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val libs = the<VersionCatalogsExtension>().named("libs")

extensions.configure<LibraryExtension> {
    // ":core:design-system" -> "app.unchain.core.designsystem"
    namespace = "app.unchain" + path.replace(":", ".").replace("-", "")
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_21) }
}

dependencies {
    add("implementation", libs.findLibrary("coroutines-android").get())
    add("implementation", libs.findLibrary("serialization-json").get())
    add("testImplementation", libs.findLibrary("junit").get())
}
