// Dark Android Settings: resource overlays (colours and styles, no code), one for Android's Settings, one for the car's own
// first page of it, and two for Android's installer (dark and light). Driftwood carries them all (:app, assets/darksettings) and installs and switches them by its
// look (icc/DarkSettings.kt). See README.md.
plugins {
    id("com.android.application")
}

android {
    namespace = "org.oceanlive.nova.darksettings"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        targetSdk = 27      // the Ocean's ICC runs Android 8.1
        // Raise it with every change of the colours: a car only takes a higher one.
        versionCode = 3
        versionName = "3"
    }
    flavorDimensions += "target"
    productFlavors {
        create("settings") {
            applicationId = "org.oceanlive.nova.darksettings"
            manifestPlaceholders += mapOf("colours" to "com.android.settings", "label" to "Driftwood dark Settings")
        }
        create("carsettings") {
            applicationId = "org.oceanlive.nova.darkcarsettings"
            manifestPlaceholders += mapOf("colours" to "com.android.car.settings", "label" to "Driftwood dark Car Settings")
        }
        create("files") {
            applicationId = "org.oceanlive.nova.darkfiles"
            manifestPlaceholders += mapOf("colours" to "com.android.documentsui", "label" to "Driftwood dark Files")
        }
        create("fileslight") {
            applicationId = "org.oceanlive.nova.lightfiles"
            manifestPlaceholders += mapOf("colours" to "com.android.documentsui", "label" to "Driftwood Files keys")
        }
        create("installerdark") {
            applicationId = "org.oceanlive.nova.installerdark"
            manifestPlaceholders += mapOf("colours" to "com.android.packageinstaller", "label" to "Driftwood dark install popup")
        }
        create("installerlight") {
            applicationId = "org.oceanlive.nova.installerlight"
            manifestPlaceholders += mapOf("colours" to "com.android.packageinstaller", "label" to "Driftwood light install popup")
        }
    }
    signingConfigs {
        // Ocean Live's release key, the same one as public Driftwood (tools/icc-release; never in git).
        System.getenv("NOVA_ICC_STORE_FILE")?.let { f ->
            create("iccRelease") {
                storeFile = file(f)
                storePassword = System.getenv("NOVA_ICC_STORE_PASSWORD")
                keyAlias = System.getenv("NOVA_ICC_KEY_ALIAS")
                keyPassword = System.getenv("NOVA_ICC_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        // Without the release key, this computer's debug key: Android takes an overlay with any signature, and Driftwood puts
        // one signed with another key in place by removing the old one first (it keeps no data).
        release {
            signingConfig = signingConfigs.findByName("iccRelease") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true      // the generated R class goes: no code is left (the colours keep their names)
        }
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

// What one style of an overlay says of another is looked up by its number in the app it colours: the installer's own numbers.
androidComponents {
    onVariants(selector().all()) { v ->
        val type = when { v.flavorName?.startsWith("installer") == true -> "style"; v.flavorName?.startsWith("files") == true -> "string"; else -> return@onVariants }
        val ids = layout.buildDirectory.file("installer-ids/${v.name}.txt").get().asFile
        ids.parentFile.mkdirs()
        ids.writeText(file(if (type == "style") "installer-ids.txt" else "files-ids.txt").readLines().filter { it.isNotBlank() }.joinToString("\n") { l -> val (name, id) = l.split(" "); "${v.applicationId.get()}:$type/$name = $id" })
        v.androidResources.aaptAdditionalParameters.addAll("--stable-ids", ids.path)
    }
}
