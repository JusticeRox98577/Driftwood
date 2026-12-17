plugins {
    // AGP 9 builds Kotlin itself (no separate Kotlin plugin). Gradle 9.9 runs on Java 17 up to the newest JDKs.
    id("com.android.application") version "9.5.3"
}

android {
    namespace = "org.oceanlive.iccsim"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.oceanlive.iccsim"
        // The ICC runs Android 8.1 (API 27); the simulator targets the same level.
        minSdk = 27
        //noinspection ExpiredTargetSdkVersion
        targetSdk = 27
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        // targetSdk 27 on purpose (it matches the car); the store rules don't apply to a dev tool.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
        abortOnError = false
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // the real org.json for unit tests (Android's is a stub there)
}
