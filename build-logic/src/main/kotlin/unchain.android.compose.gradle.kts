// An Android library that draws UI.
import com.android.build.api.dsl.LibraryExtension

plugins {
    id("unchain.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

val libs = the<VersionCatalogsExtension>().named("libs")

extensions.configure<LibraryExtension> {
    buildFeatures { compose = true }
}

dependencies {
    add("implementation", platform(libs.findLibrary("compose-bom").get()))
    add("implementation", libs.findLibrary("compose-ui").get())
    add("implementation", libs.findLibrary("compose-foundation").get())
    add("implementation", libs.findLibrary("compose-material3").get())
    add("implementation", libs.findLibrary("compose-icons-extended").get())
    add("implementation", libs.findLibrary("androidx-lifecycle-runtime").get())
    add("implementation", libs.findLibrary("androidx-lifecycle-viewmodel").get())
    add("implementation", libs.findLibrary("androidx-activity-compose").get())
}
