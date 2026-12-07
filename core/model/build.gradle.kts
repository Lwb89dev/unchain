plugins { id("unchain.jvm.library") }

dependencies {
    api(project(":core:common"))
    api(project(":protocol:nostr"))
    api(project(":protocol:blossom"))
    api(libs.coroutines.core)
    api(libs.serialization.json)
}
