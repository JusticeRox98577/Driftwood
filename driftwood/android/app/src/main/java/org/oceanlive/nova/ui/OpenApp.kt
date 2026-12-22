package org.oceanlive.nova.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.CoastPlaySwap

/**
 * Opens another app from a Driftwood screen, one way for all of them: the driving rule first (video, games and
 * browsers only in Park, car/Driving.kt), CoastPlay through its swap, and a refusal by Android (an app just removed or
 * switched off, a launcher activity that needs a permission) as words instead of a crash of the home screen.
 */
object OpenApp {
    /** Opens [pkg] ([activity]: that launcher icon's own screen, else the app's first one). Null, or the words to show. */
    fun launch(c: Context, pkg: String, name: String? = null, activity: ComponentName? = null): String? {
        if (!allowed(pkg)) return Driving.parkOnly(Hub.state.value.vehicle)
        if (CoastPlaySwap.openFromNova(c, pkg)) return null
        val failed = "Couldn't open ${name ?: "the app"}."
        return runCatching {
            // with the package too, as getLaunchIntentForPackage sets it: only an equal intent brings a running app back as it
            // was (opened from the dock before); without it Android puts a second first screen on top
            val i = if (activity != null) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg).setComponent(activity)
                else c.packageManager.getLaunchIntentForPackage(pkg) ?: return failed
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        }.getOrDefault(failed)
    }

    /** Opens [i] (a web page, a file) in the app that handles it, under the same rule. Null, or the words to show. */
    fun view(c: Context, i: Intent, failed: String = "Couldn't open it."): String? = runCatching {
        val pkg = i.`package` ?: c.packageManager.resolveActivity(i, 0)?.activityInfo?.packageName ?: return failed
        // "android" is the "open with" chooser: then every app it would list has to be allowed
        val pkgs = if (pkg != "android") listOf(pkg) else c.packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName }
        if (!pkgs.all(::allowed)) return Driving.parkOnly(Hub.state.value.vehicle)
        c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    }.getOrDefault(failed)

    private fun allowed(pkg: String) = Driving.mayOpen(pkg, Hub.state.value.vehicle)
}
