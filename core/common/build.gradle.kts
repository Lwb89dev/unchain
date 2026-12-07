plugins { id("unchain.jvm.library") }

dependencies {
    api(libs.okhttp)
    api(libs.coroutines.core)
}
