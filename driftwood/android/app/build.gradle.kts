import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("app.cash.paparazzi")
}

// Release signing: only the owner's Ocean Live upload key (the same key as the phone app), from
// keystore.properties (local) or the ANDROID_* secrets (the "Nova app release" workflow). There is no
// fallback key, so nobody else can make a build that installs as an update over an official one.
val upload = Properties()
val uploadFile = rootProject.file("keystore.properties")
if (uploadFile.exists()) uploadFile.inputStream().use { upload.load(it) }
val uploadStore: String? = upload.getProperty("storeFile") ?: System.getenv("ANDROID_STORE_FILE")

// The owner's key for his private update channel (app-icc): only the iccFast build (his car) carries it, sent to
// hardware.oceanlive.org as X-Nova-Owner-Key (update/Updater.kt). From the Gradle property novaOwnerKey
// (~/.gradle/gradle.properties or -PnovaOwnerKey=...) or the NOVA_OWNER_KEY environment variable; never in git.
// Without it the iccFast build still builds (with a warning), but can't get updates once the server's channel is
// locked; -PnovaRequireOwnerKey=true (tools/icc-release/icc-release.sh) makes that an error instead.
// Developer-options password for the dashboard: only its SHA-256, and only from the maintainer's own
// ~/.gradle/gradle.properties (novaDevPasswordSha256) or NOVA_DEV_PASSWORD_SHA256. Never in the repo. Without it the
// developer options are off.
val devPasswordSha256: String = ((findProperty("novaDevPasswordSha256") as String?) ?: System.getenv("NOVA_DEV_PASSWORD_SHA256") ?: "")
    .trim().lowercase().takeIf { Regex("[0-9a-f]{64}").matches(it) } ?: ""
val ownerKey: String = ((findProperty("novaOwnerKey") as String?) ?: System.getenv("NOVA_OWNER_KEY") ?: "").trim()
if (ownerKey.isNotEmpty() && !Regex("[A-Za-z0-9._~-]+").matches(ownerKey))
    throw GradleException("novaOwnerKey: only letters, digits and . _ ~ - (URL-safe)")

// The folder with this build's own backup drawings, if ~/.gradle/gradle.properties or -P names one that is there (below);
// "none": it is meant to have none.
val drawingsAsked: String? = (findProperty("driftwoodBackupDrawings") as String?)?.trim()?.takeIf { it.isNotEmpty() }
val drawingsFolder: String? = drawingsAsked?.takeIf { it != "none" }
val ownDrawings: File? = drawingsFolder?.let(::File)?.takeIf { it.isDirectory }

// iccFast only: a folder outside this repository with something the owner tries on the owner's car first (java/ and assets/);
// without the property, and in every other build, there is none of it.
val ownTrial: File? = (findProperty("driftwoodOwnTrial") as String?)?.trim()?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory }

// iccFast only: whether this build switches remote diagnostics on by itself, once (icc/RemoteDiag.kt).
val ownSwitches: Boolean = (findProperty("driftwoodOwnSwitches") as String?)?.trim() == "on"

// The car-data bridge payload (bridge/bridge.dex), bundled into the public and tester builds so they inject the bridge
// themselves like the owner build (which gets it from driftwoodOwnTrial). The property names a folder holding bridge/bridge.dex;
// the dex is never committed. Without it those builds fall back to the separate bridge app.
val bridgeAssets: File? = (findProperty("driftwoodBridgeAssets") as String?)?.trim()?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory }

// iccPublic only: the note of a beta (tools/icc-release/publish.sh). Names a folder holding help/beta_note.txt, which "What's
// new" then shows first (ui/WhatsNew.kt). Not given: a public build, without one.
val betaNote: File? = (findProperty("driftwoodBetaNote") as String?)?.trim()?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isDirectory }

android {
    namespace = "org.oceanlive.nova"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.oceanlive.nova"
        // The SMARC module's Android (RK3568 BSP) is Android 11 or newer.
        // ICC test builds pass -PnovaMinSdk=26 (the Ocean ICC runs Android 8.1, API 27).
        minSdk = (project.findProperty("novaMinSdk") as String?)?.toInt() ?: 30
        targetSdk = 35
        // Version: a new versionName for each major update; BUILD_NUMBER counts the builds of that version from 1.
        // Android needs versionCode to always grow, so it is made from both: 0.1.1 build 7 -> 101007.
        versionName = "0.1.1"
        val build = System.getenv("BUILD_NUMBER")?.toIntOrNull() ?: 1
        val (maj, min, pat) = versionName!!.split(".").map { it.toInt() }
        versionCode = (maj * 10000 + min * 100 + pat) * 1000 + build
        // Which release this build takes updates from: the Android 8 build (the Ocean's ICC) has its own.
        resValue("string", "update_app_target", if (minSdk!! < 30) "app-icc" else "app")
        // No owner key in any build but iccFast (below).
        buildConfigField("String", "NOVA_OWNER_KEY", "\"\"")
        // Only the owner's test build (iccFast): sends this car's id (X-Nova-Device) with app-icc requests and offers the
        // move to public Nova when the server says this isn't the owner's car (handover/SwitchOut.kt, docs/nova-switch.md).
        buildConfigField("boolean", "NOVA_ICC_TEST", "false")
        // The test builds, the owner's and the testers' (OwnerPreview.kt): what is only shown and hasn't come to every build yet.
        buildConfigField("boolean", "OWNER_PREVIEW_FEATURES", "false")
        buildConfigField("boolean", "OWN_SWITCHES", "false")
        // The steering wheel moves back to where a driver saved it, after a tap (icc/WheelRecall.kt): only in a build for one's own car (iccLocal) so far.
        buildConfigField("boolean", "WHEEL_RECALL", "false")
        buildConfigField("String", "NOVA_DEV_PASSWORD_SHA256", "\"$devPasswordSha256\"")
        // Only the ABIs Nova runs on: the ICC (x86_64 Atom) and the SMARC / AI boxes (arm64). Vosk's libvosk.so is ~10 MB
        // per ABI (stored uncompressed), so the other ABIs would add ~20 MB more to every APK update for nothing.
        // The ICC's over-the-air builds (iccFast, iccPublic) drop arm64 by themselves (androidComponents, below).
        // Any other build can be narrowed by hand: ./gradlew assembleRelease -PnovaAbis=x86_64
        ndk { abiFilters += (findProperty("novaAbis") as String?)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: listOf("x86_64", "arm64-v8a") }
    }
    signingConfigs {
        // Ocean Live's release key for the public ICC build, given by tools/icc-release.sh (kept in R2, never in git).
        System.getenv("NOVA_ICC_STORE_FILE")?.let { f ->
            create("iccRelease") {
                storeFile = file(f)
                storePassword = System.getenv("NOVA_ICC_STORE_PASSWORD")
                keyAlias = System.getenv("NOVA_ICC_KEY_ALIAS")
                keyPassword = System.getenv("NOVA_ICC_KEY_PASSWORD")
            }
        }
        if (uploadStore != null) create("upload") {
            storeFile = rootProject.file(uploadStore)
            storePassword = upload.getProperty("storePassword") ?: System.getenv("ANDROID_STORE_PASSWORD")
            keyAlias = upload.getProperty("keyAlias") ?: System.getenv("ANDROID_KEY_ALIAS")
            keyPassword = upload.getProperty("keyPassword") ?: System.getenv("ANDROID_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed only with the owner's upload key. Without it the release APK is left unsigned.
            if (uploadStore != null) signingConfig = signingConfigs.getByName("upload")
        }
        // The over-the-air build for the owner's ICC: optimised like a release (not debuggable, so Android
        // compiles it fully and Compose drops its debug checks), but signed with the same key as the debug
        // builds already on the car, so it installs over them.
        // It also has what stays on the owner's car because nobody has seen it in one (OwnerPreview.untriedCommands): build it for
        // a car of your own only at your own risk.
        create("iccFast") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            // No R8 shrinking: a smaller APK isn't worth any risk of code the car needs being removed.
            isMinifyEnabled = false
            matchingFallbacks += listOf("release")
            buildConfigField("String", "NOVA_OWNER_KEY", "\"$ownerKey\"")
            buildConfigField("boolean", "NOVA_ICC_TEST", "true")
            buildConfigField("boolean", "OWNER_PREVIEW_FEATURES", "true")
            buildConfigField("boolean", "OWN_SWITCHES", "$ownSwitches")
        }
        // The public ICC build: the same app for everyone else's car, signed with Ocean Live's release key and updated
        // from its own channel (app-icc-public), so it never mixes with the owner's test-key builds.
        create("iccPublic") {
            initWith(getByName("iccFast"))
            signingConfig = signingConfigs.findByName("iccRelease")
            resValue("string", "update_app_target", "app-icc-public")
            buildConfigField("String", "NOVA_OWNER_KEY", "\"\"")   // initWith copied iccFast's: everyone else's car has none
            buildConfigField("boolean", "NOVA_ICC_TEST", "false")       // nor the device id, nor the move to public Nova
            buildConfigField("boolean", "OWNER_PREVIEW_FEATURES", "false")  // nor is it a test build (initWith copied "true")
            buildConfigField("boolean", "OWN_SWITCHES", "false")
        }
        // Opt-in CoastPlay window evaluation on an ICC. No signing or publishing channel.
        if (project.findProperty("novaPanelPreview") == "true") {
            create("iccLocal") {
                initWith(getByName("iccPublic"))
                signingConfig = null
                matchingFallbacks += listOf("release")
                resValue("string", "update_app_target", "local-icc-no-ota")
                buildConfigField("boolean", "WHEEL_RECALL", "true")
            }
        }
        // The testers' build: the public build (same key, same target, so it installs over it and back) as a test build, for
        // what is to be looked at before everybody gets it. Published only to channel "owner", which the update server gives to
        // the cars the owner put on the list (hardware/src/releases.ts allowCar). No owner key, and no untried commands to the
        // car (OwnerPreview.untriedCommands).
        create("iccTester") {
            initWith(getByName("iccPublic"))
            buildConfigField("boolean", "OWNER_PREVIEW_FEATURES", "true")
        }
    }
    // OV Oops' backup drawings (ui/BackupDrawings.kt): a build may bring some of its own. iccFast takes them from the folder
    // the Gradle property driftwoodBackupDrawings names, wherever that is; without it, and in every other build, there are none.
    buildTypes.forEach { type ->
        sourceSets.getByName(type.name).java.srcDir(ownDrawings?.takeIf { type.name == "iccFast" } ?: "src/noBackup/java")
        if (type.name == "iccFast" && ownTrial != null) sourceSets.getByName(type.name).apply { java.srcDir(File(ownTrial, "java")); assets.srcDir(File(ownTrial, "assets")) }
        // public and tester get only the bridge payload (iccFast already has it from the owner overlay above).
        if (bridgeAssets != null && (type.name == "iccPublic" || type.name == "iccTester")) sourceSets.getByName(type.name).assets.srcDir(bridgeAssets)
        if (betaNote != null && type.name == "iccPublic") sourceSets.getByName(type.name).assets.srcDir(betaNote)
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true      // BuildConfig.NOVA_OWNER_KEY, NOVA_ICC_TEST and OWNER_PREVIEW_FEATURES only
    }
    // Publishing runs no checks of the code (as in switcher and setup): lint would otherwise be part of assembleIcc*.
    lint { checkReleaseBuilds = false; abortOnError = false }
    androidResources { noCompress += "bin" }     // read as it lies in the APK: nothing to unpack
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // @Preview only (design-time demos, e.g. ui/InstallProgress.kt); compile-time, nothing in the APK
    compileOnly("androidx.compose.ui:ui-tooling-preview")
    // The live map on the Navigate card (OpenStreetMap tiles, caching, the position marker).
    implementation("org.osmdroid:osmdroid-android:6.1.18")
    // Turn-by-turn navigation's map (nav/map/NavMap.kt): MapLibre Native, OpenGL ES 3.0 build. 13.0.2 is the newest that
    // still needs only kotlin-stdlib 2.0.x (13.1+ wants Kotlin 2.2). Loaded only when the Navigate tab opens.
    implementation("org.maplibre.gl:android-sdk-opengl:13.0.2")
    // system API stand-ins (android.os.UpdateEngine); the real classes come from the Nova system image
    compileOnly(project(":stubs"))
    // QR codes for pairing phones (encoding only)
    implementation("com.google.zxing:core:3.5.3")
    // Offline voice commands (voice/VoiceEngine.kt): Vosk speech recognition, on-device only. The language model is not
    // bundled; it is downloaded on demand into filesDir (voice/VoiceModel.kt). Brings JNA (aar) with it.
    implementation("com.alphacephei:vosk-android:0.3.75")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // real org.json for unit tests (Android's is a stub there)
}

// The ICC builds (iccFast for the owner's car, iccPublic for everyone else's, channels app-icc / app-icc-public) only ever
// run on the ICC's Intel Atom (x86_64), so their arm64 libraries (Vosk, MapLibre, JNA: ~23 MB) are left out of every
// update download. The release build keeps both ABIs (the SMARC module, AI boxes and phones are arm64). This is done per
// variant here because a build type's ndk.abiFilters is added to defaultConfig's, not put in its place.
// -PnovaAbis=... still decides for every build when it is given.
androidComponents {
    onVariants(selector().all()) { variant ->
        if (findProperty("novaAbis") == null && iccOnly(variant.buildType))
            variant.packaging.jniLibs.excludes.addAll("lib/arm64-v8a/**", "lib/armeabi-v7a/**", "lib/x86/**")
    }
}

// An iccFast build without the owner's key says so (it builds, but the locked app-icc channel won't serve it), and so
// does one that isn't told about backup drawings (it would look otherwise than the last); both stop with
// -PnovaRequireOwnerKey=true (a build that is going to be published to app-icc).
gradle.taskGraph.whenReady {
    if (allTasks.none { it.project == project && it.name.contains("IccFast") }) return@whenReady
    val required = (findProperty("novaRequireOwnerKey") as String?)?.toBoolean() == true
    if (ownerKey.isEmpty() && required)
        throw GradleException("iccFast without novaOwnerKey (or NOVA_OWNER_KEY): it would be published to app-icc and lock the owner's car out of updates.")
    if (ownerKey.isEmpty())
        logger.warn("WARNING: iccFast without novaOwnerKey (or NOVA_OWNER_KEY): this build can't get app-icc updates once that channel is locked.")
    else if (ownerKey.length < 32)
        logger.warn("WARNING: novaOwnerKey is shorter than 32 characters.")
    if (drawingsFolder != null && ownDrawings == null)
        throw GradleException("driftwoodBackupDrawings names a folder that isn't there: this build would go without its backup drawings.")
    if (drawingsAsked == null && required)
        throw GradleException("iccFast without driftwoodBackupDrawings: it would be published without backup drawings of its own. Name their folder, or -PdriftwoodBackupDrawings=none if it is meant to have none.")
    if (drawingsAsked == null) logger.warn("WARNING: iccFast without driftwoodBackupDrawings: this build has no backup drawings of its own.")
    // The key only goes with app-icc, which needs the Android 8 build (-PnovaMinSdk=26); otherwise this is the "app" target.
    if ((android.defaultConfig.minSdk ?: 30) >= 30)
        logger.warn("WARNING: iccFast without -PnovaMinSdk=26 takes updates from \"app\", not app-icc (and sends no owner key).")
}

/** Pure: whether a build type is one of the ICC-only builds (x86_64 only). */
fun iccOnly(buildType: String?): Boolean = buildType == "iccFast" || buildType == "iccPublic" || buildType == "iccTester"

// Driftwood's version, for both car builds. Every update that is more than a small fix gets a higher one, by its size:
// 2.1.1 for a round of fixes, 2.2.0 for new features or screens, 3.0.0 for a redesign or a big rework. The build
// counts go on; they don't start again. Its notes go into src/main/assets/help/whats_new.txt ("What's new" in Settings;
// StockFirstTest fails while they are missing).
val driftwoodVersion = "2.25.0"

// The owner's car is one version ahead while something is tried there first (now the Phone page, which has no notes yet).
// When it goes to everybody, raise driftwoodVersion to this, with its notes.
val ownerVersion = "2.25.0"

// The owner's test build shows its own; its versionCode keeps the 0.1.1 count above, so the owner's car (and the
// app-icc channel's ordering) carries on unchanged.
androidComponents {
    onVariants(selector().withBuildType("iccFast")) { variant ->
        variant.outputs.forEach { out -> out.versionName.set(ownerVersion) }
    }
}

// The public ICC build has its own build count (the owner's car stays on the 0.1.x count). Its versionCode is made
// from the version the same way: 2.0.0 build 44 -> 20000044, 2.1.0 build 45 -> 20100045.
// The testers' build (iccTester) shares that count: publish it after the public build of the same version, with the next
// number, or a tester's car would go back to the public build.
androidComponents {
    onVariants(selector().all()) { variant ->
        if (variant.buildType != "iccPublic" && variant.buildType != "iccTester") return@onVariants
        val build = System.getenv("PUBLIC_BUILD_NUMBER")?.toIntOrNull() ?: 1
        val (maj, min, pat) = driftwoodVersion.split(".").map { it.toInt() }
        variant.outputs.forEach { out ->
            out.versionName.set(driftwoodVersion)
            out.versionCode.set((maj * 10000 + min * 100 + pat) * 1000 + build)
        }
    }
}

// Nova Switch (android/switcher, docs/nova-switch.md) goes into the owner's test build (iccFast) as an asset
// (handover/SwitchOut.kt, SwitchPins.HELPER_ASSET), so a car that isn't the owner's can move to public Nova without
// another download. It is :switcher's release build: signed with Ocean Live's release key (NOVA_ICC_* from
// tools/icc-release.sh) and pinned to the test certificate(s) (-PnovaSwitchTestCerts or NOVA_SWITCH_TEST_CERTS). Test
// Nova checks the bundled APK's certificate before installing it, so an unsigned or debug-signed one is never used.
// Without pinned certificates nothing is bundled (test Nova then asks the update server's nova-switcher target); a
// build that is going to be published (-PnovaRequireOwnerKey=true) stops instead. Unit tests never need any of this.
val switchCerts: List<String> = ((findProperty("novaSwitchTestCerts") as String?) ?: System.getenv("NOVA_SWITCH_TEST_CERTS") ?: "")
    .split(',').map { it.trim().lowercase() }.filter { it.matches(Regex("[0-9a-f]{64}")) }
val switchSigned = System.getenv("NOVA_ICC_STORE_FILE") != null

/** Copies :switcher's release APK into a generated assets folder as novaswitch/novaswitch.apk. */
abstract class BundleNovaSwitch : DefaultTask() {
    @get:InputFiles abstract val apks: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val found = apks.files.flatMap { f -> if (f.isDirectory) f.listFiles()?.filter { it.name.endsWith(".apk") }.orEmpty() else listOf(f) }
            .filter { it.name.endsWith(".apk") }
        if (found.size != 1) throw GradleException("Nova Switch: expected one release APK from :switcher, found ${found.map { it.name }}")
        val dir = File(out, "novaswitch").apply { mkdirs() }
        found[0].copyTo(File(dir, "novaswitch.apk"), overwrite = true)
    }
}

if (switchCerts.isNotEmpty()) {
    val bundleSwitch = tasks.register<BundleNovaSwitch>("bundleNovaSwitch") {
        dependsOn(":switcher:assembleRelease")
        apks.from(project(":switcher").layout.buildDirectory.dir("outputs/apk/release"))
        outputDir.set(layout.buildDirectory.dir("generated/novaSwitch/assets"))
    }
    androidComponents {
        onVariants(selector().withBuildType("iccFast")) { variant ->
            variant.sources.assets?.addGeneratedSourceDirectory(bundleSwitch, BundleNovaSwitch::outputDir)
        }
    }
}

// The add-ons that make Android's own Settings dark and its installer a popup (android/darksettings) go into every build as assets
// (icc/DarkSettings.kt installs them, on the Ocean's own screen only).
abstract class BundleDarkSettings : DefaultTask() {
    @get:InputFiles abstract val apks: ConfigurableFileCollection
    @get:Input abstract val flavors: ListProperty<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        for (flavor in flavors.get()) {
            val found = apks.files.filter { it.parentFile.name == flavor }.flatMap { it.listFiles()?.filter { f -> f.name.endsWith(".apk") }.orEmpty() }
            if (found.size != 1) throw GradleException("Dark Settings: expected one $flavor APK from :darksettings, found ${found.map { it.name }}")
            found[0].copyTo(File(out, "darksettings/$flavor.apk"))
        }
    }
}

androidComponents {
    onVariants(selector().all()) { variant ->
        val bundle = tasks.register<BundleDarkSettings>("bundleDarkSettings" + variant.name.replaceFirstChar { it.uppercase() }) {
            dependsOn(":darksettings:assembleRelease")
            flavors.set(listOf("settings", "carsettings", "files", "fileslight", "installerdark", "installerlight"))
            // (only the release ones: beside them :darksettings puts its debug builds, which this must not wait for)
            apks.from(flavors.get().map { project(":darksettings").layout.buildDirectory.dir("outputs/apk/$it/release") })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(bundle, BundleDarkSettings::outputDir)
    }
}

// Only the publish path stops: a published test build must carry a signed Nova Switch. Unit tests and local builds don't.
gradle.taskGraph.whenReady {
    val packing = allTasks.any { it.project == project && (it.name == "assembleIccFast" || it.name == "packageIccFast" || it.name == "bundleIccFast") }
    if (!packing) return@whenReady
    val publishing = (findProperty("novaRequireOwnerKey") as String?)?.toBoolean() == true
    val why = when {
        switchCerts.isEmpty() -> "no test certificate pinned for Nova Switch (-PnovaSwitchTestCerts=<sha256>[,...] or NOVA_SWITCH_TEST_CERTS)"
        !switchSigned -> "Nova Switch would be unsigned (NOVA_ICC_STORE_FILE and the other NOVA_ICC_* variables aren't set)"
        else -> null
    } ?: return@whenReady
    if (publishing) throw GradleException("iccFast for publishing: $why. Leaked test builds couldn't move to public Nova.")
    logger.warn("WARNING: iccFast: $why; test Nova then gets Nova Switch from the update server (nova-switcher), if it is there.")
}
