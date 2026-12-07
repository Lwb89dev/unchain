plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.agp.gradle)
    implementation(libs.kotlin.gradle)
    implementation(libs.compose.compiler.gradle)
    implementation(libs.serialization.gradle)
    implementation(libs.ksp.gradle)
}
