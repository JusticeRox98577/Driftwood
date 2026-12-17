// Nova Switch: the tiny helper that moves a car from a leaked Nova test build (0.1.x, the owner's test key) to the
// public Nova 1.0.0 (Ocean Live's release key). Android won't install one over the other (different keys), so this
// app, started by test Nova, removes the test build, installs the public one and hands a few safe settings to it.
// See docs/nova-switch.md. Kotlin, plain Android views, no libraries.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// SHA-256 of the test builds' signing certificate(s), comma separated: only a Nova signed with one of these may hand
// settings over. A certificate hash is public, not a key. e.g. ./gradlew :switcher:assembleRelease -PnovaSwitchTestCerts=ab12…
val testCerts = ((findProperty("novaSwitchTestCerts") as String?) ?: System.getenv("NOVA_SWITCH_TEST_CERTS") ?: "")
    .split(',').map { it.trim().lowercase() }.filter { it.matches(Regex("[0-9a-f]{64}")) }

android {
    namespace = "org.oceanlive.novaswitch"
    compileSdk = 35
    defaultConfig {
        applicationId = "org.oceanlive.novaswitch"
        minSdk = 26
        targetSdk = 27      // the Ocean's ICC runs Android 8.1
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "TEST_CERTS", "\"${testCerts.joinToString(",")}\"")
    }
    signingConfigs {
        // Ocean Live's release key, the same one as public Nova (tools/icc-release.sh; kept in R2, never in git).
        System.getenv("NOVA_ICC_STORE_FILE")?.let { f ->
            create("iccRelease") {
                storeFile = file(f)
                storePassword = System.getenv("NOVA_ICC_STORE_PASSWORD")
                keyAlias = System.getenv("NOVA_ICC_KEY_ALIAS")
                keyPassword = System.getenv("NOVA_ICC_KEY_PASSWORD")
                // v1 as well as v2: with minSdk 26 AGP would sign v2 only, and test Nova reads the bundled APK's signer
                // with getPackageArchiveInfo(GET_SIGNATURES) on the ICC's Android 8.1, which reads v1 for certain.
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfigs.findByName("iccRelease")?.let { signingConfig = it }
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

// A release build must pin the owner's test certificate(s): without them it would refuse every hand-over (the APK and
// the settings are only taken from a test Nova signed with a pinned certificate), and so would be useless on cars.
// Only the debug build, signed with a debug key that neither Nova build accepts as Nova Switch, may go without.
val checkTestCerts = tasks.register("checkNovaSwitchTestCerts") {
    val pinned = testCerts.isNotEmpty()
    doLast {
        if (!pinned) throw GradleException(
            "Nova Switch release: no test certificate pinned. Pass -PnovaSwitchTestCerts=<sha256>[,...] or set NOVA_SWITCH_TEST_CERTS.")
    }
}
tasks.configureEach {
    if (name == "packageRelease" || name == "bundleRelease" || name == "assembleRelease") dependsOn(checkTestCerts)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // real org.json for unit tests (Android's is a stub there)
}
