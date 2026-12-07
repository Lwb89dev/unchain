plugins {
    id("unchain.jvm.library")
    `java-test-fixtures`
}

dependencies {
    api(project(":core:common"))
    api(project(":protocol:nostr"))
    api(libs.okhttp)
    testFixturesApi(libs.okhttp.mockwebserver)
    testFixturesImplementation(libs.serialization.json)
    testImplementation(libs.secp256k1.jvm)
}
