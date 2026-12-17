package org.oceanlive.novaswitch

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.content.ComponentName
import org.oceanlive.novaswitch.logic.ApkCheck
import org.oceanlive.novaswitch.logic.CallerCheck
import org.oceanlive.novaswitch.logic.Facts
import org.oceanlive.novaswitch.logic.Pins
import org.oceanlive.novaswitch.logic.hex
import java.security.MessageDigest

/** What Android says about installed apps and APK files, reduced to certificate hashes. */
object Pm {
    @Suppress("DEPRECATION")
    fun certs(pi: PackageInfo?): List<String>? =
        pi?.signatures?.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }

    @Suppress("DEPRECATION")
    fun installed(c: Context, pkg: String): PackageInfo? =
        try { c.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES) } catch (e: PackageManager.NameNotFoundException) { null }

    fun isSystem(pi: PackageInfo?): Boolean {
        val f = pi?.applicationInfo?.flags ?: return false
        return f and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }

    @Suppress("DEPRECATION")
    fun versionCode(pi: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()

    @Suppress("DEPRECATION")
    fun archive(c: Context, path: String): PackageInfo? = c.packageManager.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)

    fun canInstall(c: Context): Boolean = runCatching { c.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    /** The pinned test certificates, and whether this build may fall back to "any non-Ocean-Live Nova" (debug only). */
    val testCerts: Set<String> by lazy { Pins.parseCerts(BuildConfig.TEST_CERTS) }
    val lenient: Boolean get() = BuildConfig.DEBUG

    fun isTestNova(c: Context, pi: PackageInfo?): Boolean =
        pi != null && CallerCheck.isTestNova(pi.packageName, certs(pi), isSystem(pi), testCerts, lenient)

    fun facts(c: Context): Facts {
        val n = installed(c, Pins.NOVA)
        return Facts(novaPresent = n != null, novaPublic = n != null && ApkCheck.isPublic(certs(n)), novaSystem = isSystem(n),
            canInstall = canInstall(c), novaTest = isTestNova(c, n))
    }

    /** Turns Nova Switch's HOME entry ([HOME_ALIAS]) on or off; only its own component, no permission needed. */
    fun setHome(c: Context, on: Boolean) {
        val cn = ComponentName(c.packageName, HOME_ALIAS)
        val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        runCatching {
            if (c.packageManager.getComponentEnabledSetting(cn) != want)
                c.packageManager.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP)
        }
    }

    /** Public Nova's start screen, opened directly (this also takes it out of Android's stopped state). False: couldn't. */
    fun openNova(c: Context): Boolean {
        val i = c.packageManager.getLaunchIntentForPackage(Pins.NOVA) ?: return false
        return runCatching { c.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    const val HOME_ALIAS = "org.oceanlive.novaswitch.HomeAlias"
}
