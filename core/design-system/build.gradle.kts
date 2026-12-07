plugins { id("unchain.android.compose") }

dependencies {
    api(platform(libs.compose.bom))
    api(libs.compose.material3)
    api(project(":core:model"))
}
