plugins { id("unchain.android.library") }

dependencies {
    api(project(":core:model"))
    implementation(libs.androidx.core)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
}
