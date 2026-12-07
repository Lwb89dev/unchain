plugins { id("unchain.jvm.library") }

dependencies {
    api(project(":core:model"))
    api(project(":core:network"))
    testImplementation(libs.secp256k1.jvm)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(testFixtures(project(":protocol:blossom")))
}
