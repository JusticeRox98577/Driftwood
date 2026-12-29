// Nova Setup: the tiny installer on the Nova Install Key (tools/nova-key). Plain Java, no libraries, so it fits the
// key's 2 MB flash with lots of room. It downloads the public Nova from hardware.oceanlive.org, checks it is signed
// with Ocean Live's release key, and opens Android's own install screen.
plugins { id("com.android.application") }

android {
    namespace = "org.oceanlive.novasetup"
    compileSdk = 35
    defaultConfig {
        applicationId = "org.oceanlive.novasetup"
        minSdk = 26
        targetSdk = 27      // the Ocean's ICC runs Android 8.1
        versionCode = 3
        versionName = "1.2"   // 1.1: falls back to oceanlive.org/latest; 1.2: the Wi-Fi menu
    }
    buildTypes {
        release { isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

dependencies {
    testImplementation("junit:junit:4.13.2")   // LatestLink (plain JVM tests; nothing ships in the APK)
}
