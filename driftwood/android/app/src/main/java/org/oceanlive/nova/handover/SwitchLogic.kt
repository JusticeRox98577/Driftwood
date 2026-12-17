package org.oceanlive.nova.handover

import org.json.JSONObject
import org.oceanlive.nova.link.Gear

/**
 * The move from a test build of Nova (0.1.x, the owner's test key) to public Nova 1.0.0 (Ocean Live's release key),
 * through the Nova Switch helper app (android/switcher). The contract is docs/nova-switch.md. Pure: tested on the PC.
 */
object SwitchPins {
    const val NOVA = "org.oceanlive.nova"
    /** The Nova Switch helper. */
    const val HELPER = "org.oceanlive.novaswitch"
    /** SHA-256 of Ocean Live's release certificate: public Nova and Nova Switch. A certificate hash is public, not a key. */
    const val PUBLIC_CERT = "b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd"
    /** Public Nova 1.0.0 and later. */
    const val MIN_PUBLIC_VERSION_CODE = 10_000_000L
    /** The biggest Nova APK taken (the same limit as Nova Switch's). */
    const val MAX_APK_BYTES = 400L * 1024 * 1024
    /** The biggest Nova Switch APK taken. */
    const val MAX_HELPER_BYTES = 20L * 1024 * 1024
    /** Test Nova's FileProvider for the hand-over (only its files/switch/ folder). */
    const val FILES_AUTHORITY = "org.oceanlive.nova.files"
    /** The folder in filesDir the hand-over files go to (res/xml/switch_paths.xml). */
    const val DIR = "switch"
    /** Nova Switch's hand-over intent and its extras. */
    const val START = "org.oceanlive.novaswitch.START"
    const val EXTRA_SHA256 = "org.oceanlive.novaswitch.SHA256"
    const val EXTRA_SIZE = "org.oceanlive.novaswitch.SIZE"
    /** Nova Switch's home entry, on while the car has no Nova. */
    const val HOME_ALIAS = "org.oceanlive.novaswitch/org.oceanlive.novaswitch.HomeAlias"
    /** Nova Switch's settings provider (public Nova takes the settings from it, once). */
    const val SETTINGS_AUTHORITY = "org.oceanlive.novaswitch.settings"
    const val SETTINGS_METHOD = "get"
    const val SETTINGS_KEY = "json"
    /** Nova Switch bundled in test Nova's assets at build time (app/build.gradle.kts, from :switcher's release build). */
    const val HELPER_ASSET = "novaswitch/novaswitch.apk"
    /** Nova Switch as its own release target on the update server, when the build carried none. */
    const val HELPER_TARGET = "nova-switcher"

    /** The shell commands test Nova runs through the car's ADB once Nova Switch is installed: they change nothing the car shows. */
    val PREP_COMMANDS = listOf(
        "appops set $HELPER REQUEST_INSTALL_PACKAGES allow",
        "pm grant $HELPER android.car.permission.CAR_SPEED",
    )
    /**
     * The shell commands that make Nova Switch the car's home screen. They run last, right before the hand-over and after
     * every check that could still stop the move ([SwitchFinish]), so a move that stops never leaves Nova Switch as home.
     */
    val HOME_COMMANDS = listOf(
        "pm enable $HOME_ALIAS",
        "cmd package set-home-activity $HOME_ALIAS",
    )
    /** Every shell command test Nova runs through the car's ADB, in order (docs/nova-switch.md, test Nova, 4). */
    val ADB_COMMANDS = PREP_COMMANDS + HOME_COMMANDS
}

/** What the car's update row says while the server sends this car the move instead of updates (never silent). */
const val UPDATES_PAUSED = "Updates paused: this car isn't on the private list"

/** The newest public Nova, as the server's "switch" answer gives it (the same shape as GET /api/updates/manifest). */
data class PublicManifest(
    val pkg: String,
    val versionCode: Long,
    val versionName: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val signer: String,
    val minSdk: Int,
) {
    fun toJson(): JSONObject = JSONObject().put("package", pkg).put("versionCode", versionCode).put("versionName", versionName)
        .put("url", url).put("sha256", sha256).put("size", size).put("signer", signer).put("minSdk", minSdk)

    companion object {
        fun fromJson(o: JSONObject?): PublicManifest? {
            if (o == null) return null
            return runCatching {
                PublicManifest(
                    pkg = o.getString("package"),
                    versionCode = o.getLong("versionCode"),
                    versionName = o.optString("versionName"),
                    url = o.getString("url"),
                    sha256 = o.getString("sha256").lowercase(),
                    size = o.getLong("size"),
                    signer = o.getString("signer").lowercase().replace(":", ""),
                    minSdk = o.optInt("minSdk", 26),
                )
            }.getOrNull()
        }
    }
}

object SwitchOffer {
    private val HEX64 = Regex("[0-9a-f]{64}")

    /**
     * Pure: the public Nova offered in an app-icc check answer ([body]): {"update":null,"switch":{"manifest":{…}}}. Null
     * when the answer has no switch, offers an update as well (then it is the owner's channel working as usual), or
     * isn't readable.
     */
    fun parse(body: String): PublicManifest? {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (o.optJSONObject("update") != null) return null
        val sw = o.optJSONObject("switch") ?: return null
        return PublicManifest.fromJson(sw.optJSONObject("manifest"))
    }

    /**
     * Pure: whether an app-icc check answer ([body]) is the server's "switch" (no update, a switch object), whatever its
     * manifest: the server has put this car off the private list, so updates stop here and the update row must say so.
     */
    fun switchSent(body: String): Boolean {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return false
        return o.optJSONObject("update") == null && o.optJSONObject("switch") != null
    }

    /** Pure: why [m] can't be the public Nova to move to on Android [sdk], or null when it can. [serverUrl]: the update server check. */
    fun problem(m: PublicManifest, sdk: Int, serverUrl: (String) -> Boolean): String? = when {
        m.pkg != SwitchPins.NOVA -> "it isn't Driftwood"
        m.signer != SwitchPins.PUBLIC_CERT -> "it isn't signed by Ocean Live"
        m.versionCode < SwitchPins.MIN_PUBLIC_VERSION_CODE -> "it isn't the public Driftwood 1.0.0 or later"
        !HEX64.matches(m.sha256) -> "its checksum is missing"
        m.size <= 0 || m.size > SwitchPins.MAX_APK_BYTES -> "its size is wrong"
        !serverUrl(m.url) -> "it isn't on Ocean Live's update server"
        m.minSdk > sdk -> "it needs a newer Android"
        else -> null
    }
}

/** What the move card does now. */
enum class SwitchCard { HIDE, SHOW, WAIT_PARK }

object SwitchDecision {
    const val LATER_MS = 24L * 60 * 60 * 1000

    /**
     * Pure: whether the "move to public Nova" card shows. Only in the owner's test build ([testBuild]), never where Nova
     * is part of the system image ([systemApp]: Nova OS), only when the server offered the move ([offered]: never for
     * the owner's car), not before a "Later" ran out ([laterUntilMs]), and only in Park (the gear Nova goes by, see
     * HeadUnit.bestGear, and no speed): any other gear, or an unknown one, waits.
     */
    fun card(testBuild: Boolean, systemApp: Boolean, offered: Boolean, gear: Gear?, speedCentiKmh: Int?,
             laterUntilMs: Long, nowMs: Long, ownerOverride: Boolean = false): SwitchCard {
        // [ownerOverride]: the owner's own car, set by hand on that car (Developer tools): never the card, whatever the server says
        if (!testBuild || systemApp || !offered || ownerOverride) return SwitchCard.HIDE
        if (laterActive(laterUntilMs, nowMs)) return SwitchCard.HIDE
        return if (parked(gear, speedCentiKmh)) SwitchCard.SHOW else SwitchCard.WAIT_PARK
    }

    /** Pure: Park, known, and standing. */
    fun parked(gear: Gear?, speedCentiKmh: Int?): Boolean = gear == Gear.P && (speedCentiKmh ?: 0) <= 0

    /** Pure: a "Later" still holds (and isn't from a clock that jumped: never more than a day ahead). */
    fun laterActive(laterUntilMs: Long, nowMs: Long): Boolean = laterUntilMs > nowMs && laterUntilMs - nowMs <= LATER_MS

    /** Pure: when a "Later" tapped at [nowMs] runs out: the next day. */
    fun laterUntil(nowMs: Long): Long = nowMs + LATER_MS

    /**
     * Pure: whether test Nova, at its start, makes itself the car's home again. Only after it made Nova Switch the home
     * itself ([handedOver]) on a car where Nova was the home before ([wasHome]), only when Nova isn't the home now
     * ([novaIsHome]), and only when Nova Switch no longer serves as home: removed ([helperInstalled] false) or its home
     * entry off ([aliasEnabled] false; Nova Switch turns it off when it isn't in the middle of a move, e.g. after "Not
     * now" or a hand-over it refused). While the entry is on, Nova Switch is in the middle of a move: left alone.
     */
    fun restoreHome(handedOver: Boolean, wasHome: Boolean, novaIsHome: Boolean, helperInstalled: Boolean, aliasEnabled: Boolean): Boolean =
        handedOver && wasHome && !novaIsHome && (!helperInstalled || !aliasEnabled)

    /** Pure: whether the "handed over" mark is done with (the home is settled one way or the other). */
    fun homeSettled(handedOver: Boolean, helperInstalled: Boolean, aliasEnabled: Boolean): Boolean =
        handedOver && (!helperInstalled || !aliasEnabled)
}

/**
 * The last steps of the move, in this order (pure: the side effects come in [Steps]; tested on the PC). Nothing that
 * changes the car's home screen runs before the last check that could still stop the move, and a hand-over that fails
 * after it gives the home back to Nova.
 */
object SwitchFinish {
    const val PARK_FIRST = "Put the car in Park first."
    const val NO_OFFER = "There's no public version to move to right now."

    interface Steps {
        /** The car's ADB steps that change nothing on screen (SwitchPins.PREP_COMMANDS). */
        fun prepare()
        /** The allow-listed settings into files/switch/ (may throw: then nothing else runs). */
        fun writeSettings()
        fun parked(): Boolean
        fun offered(): Boolean
        /** SwitchPins.HOME_COMMANDS; true when they ran (the car's ADB answered). */
        fun makeHelperHome(): Boolean
        /** Starts Nova Switch with the hand-over (may throw). */
        fun handOver()
        /** Nova as home again (only if it was before; SwitchOut). */
        fun restoreNovaHome()
    }

    /** Null when Nova Switch has the hand-over, else why not (and the home screen is as it was). */
    fun run(s: Steps): String? {
        s.prepare()
        s.writeSettings()
        if (!s.parked()) return PARK_FIRST
        if (!s.offered()) return NO_OFFER
        val home = s.makeHelperHome()
        try {
            s.handOver()
        } catch (e: Exception) {
            if (home) runCatching { s.restoreNovaHome() }
            throw e
        }
        return null
    }
}

object ApkCheck {
    /**
     * Pure: why an APK (or an installed app) isn't [wantPkg] signed with exactly [wantCert] at [minVersion] or later;
     * null when it is. [certs]: SHA-256 of each signing certificate (null: unreadable).
     */
    fun problem(wantPkg: String, wantCert: String, minVersion: Long, pkg: String?, certs: List<String>?, versionCode: Long): String? = when {
        pkg == null -> "it isn't an Android app"
        pkg != wantPkg -> "it is the wrong app ($pkg)"
        certs == null || certs.size != 1 -> "its signature couldn't be read"
        certs[0].lowercase() != wantCert -> "it isn't signed by Ocean Live"
        versionCode < minVersion -> "it is too old"
        else -> null
    }

    /** Pure: public Nova. */
    fun publicNova(pkg: String?, certs: List<String>?, versionCode: Long): String? =
        problem(SwitchPins.NOVA, SwitchPins.PUBLIC_CERT, SwitchPins.MIN_PUBLIC_VERSION_CODE, pkg, certs, versionCode)

    /** Pure: Nova Switch. */
    fun helper(pkg: String?, certs: List<String>?, versionCode: Long): String? =
        problem(SwitchPins.HELPER, SwitchPins.PUBLIC_CERT, 1, pkg, certs, versionCode)

    /** Pure: a download matches what was promised: the same size and SHA-256. */
    fun sameFile(wantSha256: String, wantSize: Long, sha256: String, size: Long): Boolean =
        wantSize > 0 && size == wantSize && sha256.lowercase() == wantSha256.lowercase()
}

/** Pure: whether an app with these ApplicationInfo [flags] is part of the system image (FLAG_SYSTEM 1, FLAG_UPDATED_SYSTEM_APP 0x80). */
fun isSystemApp(flags: Int): Boolean = flags and (0x1 or 0x80) != 0
