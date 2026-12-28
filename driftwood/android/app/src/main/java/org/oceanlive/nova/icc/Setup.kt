package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Checks and one-tap fixes for the first-start tour (ui/Onboarding.kt). Each "do it" runs over the car's own ADB
 * (LocalAdb) and is blocking: call it off the main thread. Each check is quick and safe on the main thread.
 */
object Setup {
    const val BACK_BUTTON = "org.oceanlive.nova/.icc.BackButtonService"
    private const val BACK_BUTTON_LONG = "org.oceanlive.nova/org.oceanlive.nova.icc.BackButtonService"

    /** Pure: whether Android's list of switched-on accessibility services includes Nova's floating buttons. */
    fun hasBackButton(enabledList: String?): Boolean =
        enabledList.orEmpty().split(':').any { it.equals(BACK_BUTTON, true) || it.equals(BACK_BUTTON_LONG, true) }

    /** Pure: the list with Nova's floating buttons added, keeping every other service the car already has on. */
    fun withBackButton(enabledList: String?): String {
        if (hasBackButton(enabledList)) return enabledList.orEmpty()
        val others = enabledList.orEmpty().split(':').filter { it.isNotBlank() }
        return (others + BACK_BUTTON).joinToString(":")
    }

    /** Pure: the shell command that stores [list], single-quoted so a `$` in another service's name (an inner class,
     *  `com.vendor/.Outer$Svc`) reaches Android as it is. */
    fun putServicesCommand(list: String): String =
        "settings put secure enabled_accessibility_services '" + list.replace("'", "'\\''") + "'"

    fun adbWorks(): Boolean = runCatching { LocalAdb.available() }.getOrDefault(false)

    fun permissionsGranted(context: Context) =
        context.checkSelfPermission("android.permission.READ_LOGS") == PackageManager.PERMISSION_GRANTED

    fun backButtonOn(context: Context) =
        hasBackButton(Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES))

    /** Switches the floating Back and Home buttons on. Returns null when it worked, or why it didn't. */
    fun turnOnBackButton(context: Context): String? {
        if (!adbWorks()) return "The car's ADB didn't answer. Use \"Open Android's settings\" instead."
        val now = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        runCatching {
            LocalAdb.exec(putServicesCommand(withBackButton(now)), 15_000)
            LocalAdb.exec("settings put secure accessibility_enabled 1", 15_000)
        }.onFailure { return it.message ?: "Couldn't switch it on." }
        Thread.sleep(800)
        return if (backButtonOn(context)) null else "Android didn't take it. Use \"Open Android's settings\" instead."
    }

    fun accessibilitySettings(context: Context) = runCatching {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    fun novaIsHome(context: Context): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName == context.packageName
    }

    fun makeNovaHome(context: Context): String? {
        if (!adbWorks()) return "The car's ADB didn't answer."
        val out = runCatching { LocalAdb.exec(homeCommand(context.packageName), 15_000).trim() }
            .getOrElse { return (it.message ?: "Couldn't set it.") + " " + PICK_HOME }
        DriveLog.add("home screen: " + out.replace('\n', ' '))
        return if (novaIsHome(context)) null else homeKept(out)
    }

    /** Pure: the command that makes [pkg] the home screen. It always says how it ended: on some cars it prints nothing else. */
    fun homeCommand(pkg: String): String =
        "cmd package set-home-activity $pkg/org.oceanlive.nova.ui.MainActivity 2>&1; echo \"exit \$?\""

    /** What to do when Android doesn't take the command: its own list of home apps always works. */
    const val PICK_HOME = "Tap \"Pick it myself\" and choose Driftwood."

    /** Pure: what the owner reads when the home screen didn't change, with what Android said to [homeCommand]. */
    fun homeKept(out: String): String {
        val lines = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val said = lines.filter { !it.startsWith("exit ") && !it.startsWith("Success") }.joinToString(" ").take(200)
        val exit = lines.lastOrNull { it.startsWith("exit ") }
        val why = when {
            said.isNotEmpty() -> ": $said"
            lines.any { it.startsWith("Success") } -> ", though it said it changed"
            else -> " and didn't say why" + (exit?.let { " ($it)" } ?: "")
        }
        return "Android kept the old home screen$why. $PICK_HOME"
    }

    /** Android's own list of home apps, where the owner picks one. Returns whether it opened. */
    fun homeSettings(context: Context): Boolean = runCatching {
        context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    fun mediaAccessOn(context: Context) =
        Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().contains(context.packageName)

    fun turnOnMediaAccess(context: Context): String? {
        if (!adbWorks()) return "The car's ADB didn't answer."
        val out = runCatching { LocalAdb.exec("cmd notification allow_listener ${context.packageName}/org.oceanlive.nova.media.MediaListener", 15_000).trim() }
            .getOrElse { return it.message ?: "Couldn't switch it on." }
        Thread.sleep(500)
        DriveLog.add("music access: " + out.ifEmpty { "no output" })
        return if (mediaAccessOn(context)) null else "Android didn't take it" + (if (out.isNotEmpty()) ": ${out.take(300)}" else ".")
    }

    fun voiceInstalled(context: Context) = Grants.FREE_VOICES.any {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    /** Downloads eSpeak from Nova's store and installs it, then makes it the voice. Null when it worked. */
    fun installVoice(context: Context, progress: (String) -> Unit): String? {
        val catalog = Store.load(context).getOrElse { return "Couldn't reach Driftwood's store: ${it.message}" }
        val app = catalog.apps.firstOrNull { it.pkg in Grants.FREE_VOICES }
            ?: return "The voice app isn't in the store right now. Try again later."
        val result = runCatching { AppInstaller.fromUrl(context, app.url, AppInstaller.Target(pkg = app.pkg, sha256 = app.sha256), progress) }.getOrElse { return it.message ?: "Install failed." }
        if (!voiceInstalled(context)) return result.ifBlank { "Finish the install on the screen Android shows, then come back." }
        Grants.ensureVoice(context)
        return null
    }
}
