plugins { id("unchain.jvm.library") }

dependencies {
    api(project(":core:model"))
    api(libs.okhttp)
    testImplementation(libs.okhttp.mockwebserver)
}
