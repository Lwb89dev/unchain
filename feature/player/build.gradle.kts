plugins { id("unchain.feature") }

dependencies {
    api(libs.media3.exoplayer)
    api(libs.media3.session)
    api(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.androidx.core)
}
