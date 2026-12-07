plugins { id("unchain.jvm.library") }

dependencies {
    api(project(":core:model"))
    api(project(":core:network"))
    testImplementation(libs.okhttp.mockwebserver)
}
