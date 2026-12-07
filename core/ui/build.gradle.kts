plugins { id("unchain.android.compose") }

dependencies {
    api(project(":core:model"))
    api(project(":core:design-system"))
    api(libs.coil.compose)
    implementation(libs.androidx.core)
}
