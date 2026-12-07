plugins { id("unchain.android.room") }

dependencies {
    api(project(":core:model"))
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.documentfile)
}
