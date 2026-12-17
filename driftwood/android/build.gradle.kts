// Same plugin versions as the Ocean Live phone app (Fisker-Ocean-Apps/android), so code moves between them easily.
plugins {
    id("com.android.application") version "8.7.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    // Screenshots of the screens on the PC (no emulator): ./gradlew :app:recordPaparazziDebug
    id("app.cash.paparazzi") version "1.3.5" apply false
}
