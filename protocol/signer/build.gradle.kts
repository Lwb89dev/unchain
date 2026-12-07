plugins { id("unchain.android.library") }

dependencies {
    api(project(":core:model"))
    api(project(":protocol:nostr"))
    implementation(project(":core:security"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core)
}
