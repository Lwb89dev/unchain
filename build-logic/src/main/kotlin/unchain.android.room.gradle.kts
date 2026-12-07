plugins {
    id("unchain.android.library")
    id("com.google.devtools.ksp")
}

val libs = the<VersionCatalogsExtension>().named("libs")

// Exported schemas are committed, so that future versions can write and test migrations.
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    add("api", libs.findLibrary("room-runtime").get())
    add("implementation", libs.findLibrary("room-ktx").get())
    add("ksp", libs.findLibrary("room-compiler").get())
}
