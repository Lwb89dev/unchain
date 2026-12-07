// A screen module. Features talk to the rest of the app only through the interfaces in
// :core:model, never through concrete engines, signers or clients.
plugins {
    id("unchain.android.compose")
}

dependencies {
    add("implementation", project(":core:common"))
    add("implementation", project(":core:model"))
    add("implementation", project(":core:design-system"))
    add("implementation", project(":core:ui"))
    add("implementation", project(":protocol:nostr"))
    add("implementation", project(":protocol:blossom"))
}
