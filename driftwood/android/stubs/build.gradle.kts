// Compile-time stand-ins for Android system APIs the Nova app uses as a privileged app in the Nova
// system image (android.os.UpdateEngine for A/B system updates). Never packaged: at run time the real
// framework classes are used.
plugins {
    id("java-library")
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
