plugins {
    id("unchain.jvm.library")
    `java-test-fixtures`
}

dependencies {
    api(project(":core:common"))
    api(libs.coroutines.core)
    api(libs.serialization.json)
    api(libs.okhttp)
    api(libs.secp256k1.common)
    testFixturesApi(libs.okhttp.mockwebserver)
    testFixturesImplementation(libs.serialization.json)
    // The Android app supplies the Android JNI library; tests need the desktop one.
    testImplementation(libs.secp256k1.jvm)
}
