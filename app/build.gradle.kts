import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.chaquo.python")
}

fun branding(name: String): String = providers.gradleProperty("unchain.$name").get()

val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

/** A machine specific value: environment first, then local.properties. Never committed. */
fun machine(env: String, property: String): String? =
    providers.environmentVariable(env).orNull ?: localProperties.getProperty(property)

val appName = branding("appName")
val baseVersionCode = branding("versionCode").toInt()
val nativeLibraries = rootProject.file("native/out/jniLibs")
val releaseKeystore = machine("UNCHAIN_KEYSTORE", "unchain.keystore")

// The yt-dlp that ships inside the APK. PyPI drops leading zeros that the release tags keep.
val ytDlpVersion = "2026.12.06"

android {
    namespace = "app.unchain"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = branding("applicationId")
        minSdk = 26
        targetSdk = 37
        versionCode = baseVersionCode * 10
        versionName = branding("versionName")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resValue("string", "app_name", appName)
        resValue("string", "app_title", appName)
        buildConfigField("String", "SOURCE_URL", "\"${branding("sourceUrl")}\"")
        buildConfigField("String", "YTDLP_VERSION", "\"$ytDlpVersion\"")
    }

    // Chaquopy needs one flavor per ABI set (APK splits would keep every Python runtime).
    flavorDimensions += "abi"
    productFlavors {
        create("universal") {
            dimension = "abi"
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
        create("armv7") {
            dimension = "abi"
            ndk { abiFilters += "armeabi-v7a" }
        }
        create("arm64") {
            dimension = "abi"
            ndk { abiFilters += "arm64-v8a" }
        }
        create("x64") {
            dimension = "abi"
            ndk { abiFilters += "x86_64" }
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = machine("UNCHAIN_KEYSTORE_PASSWORD", "unchain.keystorePassword")
                keyAlias = machine("UNCHAIN_KEY_ALIAS", "unchain.keyAlias")
                keyPassword = machine("UNCHAIN_KEY_PASSWORD", "unchain.keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without a keystore the APK stays unsigned. UNCHAIN_DEBUG_SIGN is for local testing only.
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug").takeIf { providers.environmentVariable("UNCHAIN_DEBUG_SIGN").isPresent }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    sourceSets {
        // FFmpeg, FFprobe, QuickJS and Arti built from source in native/.
        getByName("main").jniLibs.directories.add(nativeLibraries.absolutePath)
    }

    packaging {
        // The executables must be extracted to disk to be run.
        jniLibs.useLegacyPackaging = true
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/**")
    }

    // Reproducible builds and no Google-only metadata in the signature block.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // The language can be changed inside the app, so a bundle must keep every language.
    bundle { language { enableSplit = false } }

    lint {
        abortOnError = true
        // Translation completeness is enforced by TranslationsTest in core:ui.
        disable += listOf("MissingTranslation", "GradleDependency", "NewerVersionAvailable")
        // One APK per ABI is intentional.
        disable += "ChromeOsAbiSupport"
        // The resource tool does not find the adaptive icon without the version qualifier.
        disable += "ObsoleteSdkInt"
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_21) }
}

// Distinct version codes per ABI so stores can offer the right APK: universal 0, v7a 1, arm64 2, x86_64 3.
androidComponents {
    onVariants { variant ->
        val abi = variant.productFlavors.first { it.first == "abi" }.second
        val offset = mapOf("universal" to 0, "armv7" to 1, "arm64" to 2, "x64" to 3).getValue(abi)
        variant.outputs.forEach { it.versionCode.set(baseVersionCode * 10 + offset) }
        val licenses = tasks.register<LicenseAssets>("${variant.name}LicenseAssets") {
            sources.from(rootProject.file("LICENSE"), rootProject.file("THIRD_PARTY_LICENSES.md"))
            artiNotices.set(rootProject.file("native/arti/THIRD_PARTY_LICENSES.txt"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(licenses, LicenseAssets::output)
    }
}

/** Ships the license texts inside the app, from the same files as the repository. */
abstract class LicenseAssets : DefaultTask() {
    @get:InputFiles
    abstract val sources: ConfigurableFileCollection
    @get:InputFile
    abstract val artiNotices: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = output.get().asFile.resolve("licenses").apply { mkdirs() }
        sources.files.forEach { it.copyTo(target.resolve(it.name), overwrite = true) }
        artiNotices.get().asFile.copyTo(target.resolve("ARTI_LICENSES.txt"), overwrite = true)
    }
}

val checkNativeLibraries by tasks.registering {
    val directory = nativeLibraries
    doLast {
        check(directory.resolve("arm64-v8a/libffmpeg.so").isFile) {
            "FFmpeg and QuickJS are missing: run native/build.sh first (see README)."
        }
        check(listOf("arm64-v8a", "armeabi-v7a", "x86_64").all { directory.resolve("$it/libnostr_arti.so").isFile }) {
            "Arti is missing: run native/arti/build.sh first (see README)."
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(checkNativeLibraries) }

chaquopy {
    defaultConfig {
        version = "3.11"
        buildPython(machine("UNCHAIN_BUILD_PYTHON", "unchain.buildPython") ?: "python3.11")
        pip {
            // Every package is pinned and nothing is resolved behind our back. mutagen (GPL) is left out.
            options("--no-deps")
            install("yt-dlp==2026.12.6")
            install("yt-dlp-ejs==0.9.0")
            install("certifi==2026.11.20")
            install("charset-normalizer==3.5.3")
            install("idna==3.20")
            install("requests==2.34.2")
            install("urllib3==2.8.0")
            install("websockets==17.4")
            install("pycryptodomex==3.21.0")
            install("Brotli==1.0.7")
        }
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":core:database"))
    implementation(project(":core:security"))
    implementation(project(":core:design-system"))
    implementation(project(":core:ui"))
    implementation(project(":protocol:nostr"))
    implementation(project(":protocol:blossom"))
    implementation(project(":protocol:signer"))
    implementation(project(":engine:downloader"))
    implementation(project(":engine:ytdlp"))
    implementation(project(":engine:ffmpeg"))
    implementation(project(":feature:home"))
    implementation(project(":feature:transfers"))
    implementation(project(":feature:library"))
    implementation(project(":feature:player"))
    implementation(project(":feature:blossom"))
    implementation(project(":feature:publish"))
    implementation(project(":feature:onboarding"))
    implementation(project(":feature:settings"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive.suite)
    implementation(libs.compose.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.work)
    implementation(libs.androidx.core)
    implementation(libs.jsoup)
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.coil.okhttp)
    implementation(libs.secp256k1.android)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(testFixtures(project(":protocol:blossom")))
    androidTestImplementation(testFixtures(project(":protocol:nostr")))
    androidTestImplementation(libs.okhttp.mockwebserver)
}
