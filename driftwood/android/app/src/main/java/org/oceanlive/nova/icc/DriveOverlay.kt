package org.oceanlive.nova.icc

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import org.oceanlive.nova.ui.NovaApp
import org.oceanlive.nova.ui.NovaTheme

/**
 * Nova on screen while driving, on the Ocean's ICC.
 *
 * The ICC's car service blocks every app that is not on Fisker's list (Fisker's own app, Settings, AutoKit)
 * as soon as the car leaves Park, and puts a "safety lock" screen in its place. Nova is the owner's
 * launcher, so when that lock covers Nova, Nova comes back as a full-screen overlay window of its
 * accessibility service (BackButtonService), which the lock does not cover. Other apps still open only in
 * Park (car/Driving.kt), and the car's own lock still applies to them.
 *
 * The overlay goes away when a real app window comes to the front: Nova itself again (back in Park), or
 * Fisker's home (long press on the floating Home button).
 */
object DriveOverlay {
    private var view: ComposeView? = null
    /** The window's root around [view]: the car's keys go through it (CarKeyFrame: this window has no activity). */
    private var frame: CarKeyFrame? = null
    private var owner: Owner? = null
    /** What the last overlay had on screen (its rememberSaveable state: scroll spots, a Settings page, typed text), so
     *  one shown again soon after a hide comes back the same, not on Home. Only for [RESTORE_MS] (see [restoreAge]). */
    private var savedState: Bundle? = null
    /** When [savedState] was kept (elapsedRealtime). */
    private var savedAt = 0L

    /** How long a hidden overlay's state is given to the next one. */
    const val RESTORE_MS = 5 * 60_000L

    /** Pure: whether state kept [ageMs] ago is still given to a new overlay: later (another drive, hours on) it starts fresh. */
    // Recovery is only for a missed startup event over our own Home task.
    internal fun recoverHome(ageMs: Long, gear: org.oceanlive.nova.link.Gear?, ownHome: Boolean,
                             ownFront: Boolean, busy: Boolean): Boolean =
        ageMs in 2_000L..60_000L && gear == org.oceanlive.nova.link.Gear.D && ownHome && ownFront && !busy

    fun restoreAge(ageMs: Long): Boolean = ageMs in 0..RESTORE_MS
    val showing get() = view != null
    private val showingState = kotlinx.coroutines.flow.MutableStateFlow(false)
    /**
     * Whether the floating Nova is up, for MainActivity: the overlay is opaque and full screen, so while it is up over
     * the activity (always on top), the activity shows nothing of its own instead of running a second, hidden copy of
     * every screen (twice the main thread and drawing work on the head unit's slow CPU). Only once the overlay has drawn:
     * before that the activity is what the driver sees, and emptied at once it flashed white on each return to Nova.
     */
    val showingFlow: kotlinx.coroutines.flow.StateFlow<Boolean> get() = showingState

    fun enabled(context: Context) = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean("driveOverlay", true)
    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean("driveOverlay", on).apply()

    /** Pure: whether a window coming to the front is the car's driving lock. */
    fun isDrivingLock(className: String?) = className?.contains("BlockingActivity") == true

    /**
     * Pure: the app that has the screen, from Android's list of windows ([windows]: AccessibilityWindowInfo's type, its layer
     * and who owns it): the uppermost app window that isn't Android's own or the car service's (the driving lock); null: none
     * such, or Android doesn't say yet.
     */
    fun frontOf(windows: List<Triple<Int, Int, String?>>): String? = windows.filter { it.first == WINDOW_TYPE_APP }.sortedByDescending { it.second }
        .mapNotNull { it.third }.firstOrNull { it.isNotEmpty() && it != "android" && it != "com.android.systemui" && !it.startsWith("com.android.car") }
    /** AccessibilityWindowInfo.TYPE_APPLICATION. */
    private const val WINDOW_TYPE_APP = 1

    /** AccessibilityWindowInfo.TYPE_INPUT_METHOD. */
    const val WINDOW_TYPE_KEYBOARD = 2

    /**
     * Pure: whether a window coming to the front is the on-screen keyboard (or one of its popups). It never says
     * anything about which app is in front: typing in the floating Nova must not take it away. Any of: the window's
     * type ([windowType], when Android tells it), the keyboard's own window class, or a window that isn't an app
     * screen ("...Activity": a keyboard's settings are a real app) of a keyboard package Android lists ([imePackages]:
     * the default and the enabled ones) or of a package named like one ("inputmethod"). The package alone isn't
     * enough for an Activity: a car whose keyboard lives in a bigger app (Fisker's) must still see that app's screens.
     * When Android says the window is another type (an app's), the package counts only for a popup (a key preview is
     * listed as an app window): the Google app is a keyboard too, and its assistant panels must still count.
     */
    fun isKeyboard(pkg: String?, className: String?, windowType: Int?, imePackages: Set<String>): Boolean {
        if (windowType == WINDOW_TYPE_KEYBOARD) return true
        if (className?.let { it.contains("inputmethodservice") || it.contains("SoftInputWindow") } == true) return true
        if (pkg == null || className?.contains("Activity") == true) return false
        val keyboardPkg = pkg in imePackages || pkg.contains("inputmethod")
        return keyboardPkg && (windowType == null || className?.contains("PopupWindow") == true)
    }

    /** Pure: the package of Settings.Secure.DEFAULT_INPUT_METHOD ("com.foo.kb/.Ime" -> "com.foo.kb"), or null. */
    fun imePackageOf(setting: String?): String? = setting?.substringBefore('/')?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Pure: whether Fisker's home just came to the front by itself (the car leaving Park, or starting up), not
     * because the owner asked for it (a long press on a floating button, which stays chosen until Nova is
     * opened again).
     */
    fun fiskerHomeUnasked(pkg: String?, className: String?, fiskerChosen: Boolean): Boolean =
        !fiskerChosen && pkg == "com.tomtom.ivi.fisker.product.fiskerapp" && isFiskerHome(className)

    /**
     * Pure: whether a window of Fisker's app is its home screen (FiskerActivity), not the climate strip
     * (buttonbar.ButtonBarActivity), the driving lock, the framework's debugpermissions.SetupActivity (which Fisker's
     * app starts and finishes by itself at car start), or a panel/popup that is no Activity at all.
     */
    fun isFiskerHome(className: String?): Boolean =
        className?.contains("Activity") == true && !className.contains("ButtonBar") && !isDrivingLock(className) &&
            !className.contains("debugpermissions") && !className.contains("SetupActivity")

    /** What Nova does when Fisker's home comes up by itself (see [fiskerHomeReaction]). */
    enum class HomeReaction { OVERLAY, WAIT_ROTATION, OPEN_NOVA, NONE }

    /**
     * Pure: what Nova does when Fisker's home comes up unasked ([fiskerHomeUnasked]). [drivingKnown]: driving is
     * confirmed (car/DriveConfirm: gear D or a real speed, held). [parked]: gear P is read. An unknown gear (this ICC
     * often can't read P) is neither: it no longer counts as driving, so it never floats Nova's window over the screen
     * on its own (that window then stayed over whatever the owner opened next in Park).
     *  - driving: Nova's window (the car's lock comes too; Nova stays on screen)
     *  - floating ("Keep Nova on top"): Nova's window, as before (nothing switches)
     *  - Nova replaces Fisker's home: the real Nova (after a Home-press rotation when Nova was in front)
     *  - else Fisker's home stays.
     * [reverse] (gear R read): never the real Nova over the camera; the overlay path, which stays down in Reverse and
     * comes back after it while driving (as before this change).
     */
    fun fiskerHomeReaction(drivingKnown: Boolean, floating: Boolean, replacesHome: Boolean, novaWasInFront: Boolean, reverse: Boolean = false): HomeReaction = when {
        drivingKnown || floating || reverse -> HomeReaction.OVERLAY
        replacesHome -> if (novaWasInFront) HomeReaction.WAIT_ROTATION else HomeReaction.OPEN_NOVA
        else -> HomeReaction.NONE
    }

    /**
     * Pure: whether Nova appearing now should hand straight back to Fisker's screen. Once the owner chose Fisker's
     * screen (long press), Fisker's app keeps sending the car "home" (Nova) by itself; Nova gives way every time
     * until the owner opens Nova on purpose ([novaAsked]: the Home button). [sinceLastBounceMs] keeps it from
     * flickering if both apps fight (at most one hand-back every 1.5 s).
     */
    fun novaBouncedBack(fiskerChosen: Boolean, novaAsked: Boolean, sinceLastBounceMs: Long): Boolean =
        fiskerChosen && !novaAsked && sinceLastBounceMs >= 1_500

    /**
     * Pure: after the owner pressed the strip's Home button while Nova was on screen (Fisker's home comes up; holding
     * it rotates the screen), whether Nova may come back now. It waits up to 5 s for a rotation to start; once the
     * screen has turned, until it has been still for 1.5 s; never longer than 25 s.
     */
    fun homeWaitDone(elapsedMs: Long, rotated: Boolean, sinceChangeMs: Long): Boolean =
        elapsedMs >= 25_000 || (!rotated && elapsedMs >= 5_000) || (rotated && sinceChangeMs >= 1_500)

    /**
     * Nova always on top: the floating Nova stays up in Park too, so a gear change (which brings Fisker's home up underneath)
     * shows nothing changing. It still steps aside for other apps, Fisker's screen when asked, and Reverse (the camera).
     */
    fun alwaysOnTop(context: Context) = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean("novaAlwaysOnTop", true)
    fun setAlwaysOnTop(context: Context, on: Boolean) =
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean("novaAlwaysOnTop", on).apply()

    /** How long the floating Nova waits outside Park for CoastPlay's window to come up. */
    const val PANEL_WAIT_MS = 10_000L

    /**
     * Pure: whether a pause of the always-on-top Nova is over. One from Park ([inPark]) ends as the car leaves Park. One for
     * CoastPlay's window while driving ends once the window is there ([panelHolds], which keeps it away by itself) or never came.
     */
    fun pauseEnds(inPark: Boolean, parkedNow: Boolean, gearKnown: Boolean, panelHolds: Boolean, sinceMs: Long): Boolean =
        if (inPark) !parkedNow && gearKnown else panelHolds || sinceMs >= PANEL_WAIT_MS

    /** How long the car's lock has to be gone before CoastPlay's window comes back: it can come straight up again. */
    const val UNCOVER_MS = 1_000L

    /**
     * Pure: whether CoastPlay's window in Driftwood's screen, there before the car's lock or the floating Nova came over it
     * ([covered]), can come back in place of the floating Nova or CoastPlay's driving window. Only once the lock is gone, where
     * the window may stand ([usable]: a gear is read, not Reverse, no camera), and with Driftwood or CoastPlay in front underneath
     * ([ownInFront]), so a covered video stays covered. Once: not while it is on its way already ([trying]).
     */
    fun panelReturns(covered: Boolean, trying: Boolean, lockUp: Boolean, usable: Boolean, ownInFront: Boolean): Boolean =
        covered && !trying && !lockUp && usable && ownInFront

    /**
     * How often CoastPlay's window comes back by itself after the lock: a car that answers each return with its lock again
     * would go on for the whole drive. After [MOST] within [WITHIN_MS] it stays away until the car is in Park.
     */
    class PanelReturns {
        private val at = ArrayDeque<Long>()
        private var over = false
        /** Whether it may come back once more, at [now] (elapsedRealtime). */
        fun may(now: Long): Boolean {
            while (at.isNotEmpty() && now - at.first() >= WITHIN_MS) at.removeFirst()
            if (at.size >= MOST) over = true
            return !over
        }
        fun came(now: Long) { at.addLast(now) }
        fun parked() { at.clear(); over = false }
        companion object { const val MOST = 3; const val WITHIN_MS = 60_000L }
    }

    /** Pure: whether the always-on-top Nova should be up now. Never in Reverse (the camera must show), nor while paused for a picker. */
    fun alwaysWanted(enabled: Boolean, novaInFront: Boolean, reverse: Boolean, paused: Boolean): Boolean =
        enabled && novaInFront && !reverse && !paused

    /**
     * Pure: for the always-on-top Nova, what a window coming to the front says about it. True: Nova's own main screen
     * or Fisker's home ([isFiskerHome]: the floating Nova stays). False: anything else the owner opened, also apps whose screens are
     * not named "...Activity" (Android's Settings) and the "Open with" chooser, and Nova's other screens (the
     * Park-only video, cast, stream test): the floating Nova steps aside. Null: says nothing (the lock, keyboard,
     * system UI, Nova's own overlay and dialogs).
     */
    fun alwaysFront(pkg: String?, className: String?, novaPkg: String, imePackages: Set<String> = emptySet(), windowType: Int? = null): Boolean? {
        if (pkg.isNullOrEmpty() || className.isNullOrEmpty() || isDrivingLock(className)) return null
        if (isKeyboard(pkg, className, windowType, imePackages)) return null
        if (pkg == "com.android.systemui" || className.contains("Toast")) return null
        return when (pkg) {
            novaPkg -> if (className.contains("MainActivity")) true else if (className.contains("Activity")) false else null
            // only Fisker's home: the climate strip, its panels and popups, SetupActivity say nothing (touching the
            // strip while a video app played in Park floated Nova over that app within half a second)
            "com.tomtom.ivi.fisker.product.fiskerapp" -> if (isFiskerHome(className)) true else null
            "android" -> if (className.contains("Resolver") || className.contains("Chooser")) false else null
            // its small notices lie over whatever is there ("Call HD" as the phone's microphone starts): only a screen of it counts
            in CoastPlaySwap.PACKAGES -> if (className.contains("Activity") || windowType == WINDOW_TYPE_APP) false else null
            else -> false
        }
    }

    /** Set by the service: called when something in the floating Nova needs a real activity (a picker, a permission screen). */
    @Volatile var needsActivity: (() -> Unit)? = null
    /** CoastPlay's window needs the real Nova under this one, also while driving. Set by BackButtonService. */
    @Volatile var needsPanel: (() -> Unit)? = null

    fun replacesHome(context: Context) = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean("novaHome", true)
    fun setReplacesHome(context: Context, on: Boolean) =
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean("novaHome", on).apply()

    /** Pure: whether a window change should take the overlay away (a real app window, not the lock, keyboard or system UI). */
    fun endsOverlay(pkg: String?, className: String?, imePackages: Set<String> = emptySet(), windowType: Int? = null): Boolean {
        if (pkg.isNullOrEmpty() || className.isNullOrEmpty() || isDrivingLock(className)) return false
        if (isKeyboard(pkg, className, windowType, imePackages)) return false
        if (!className.contains("Activity")) return false       // dialogs, toasts, keyboards, our own overlay
        // the car's own app: only its home screen is a real app in front. The climate strip (on the other display) and
        // the SetupActivity the framework starts and ends by itself used to take Nova's window off the driving lock.
        if (className.contains("debugpermissions")) return false
        if (pkg.startsWith("com.tomtom.ivi")) return isFiskerHome(className)
        // (a keyboard's own Activity, its settings, is a real app: the same rule as isKeyboard and alwaysFront)
        return !(pkg == "com.android.systemui" || pkg == "android")
    }

    fun show(service: android.accessibilityservice.AccessibilityService, raise: () -> Unit) {
        if (view != null || !enabled(service)) return
        SteeringAdjustRunner.cancelRecall()                       // the screen with its Stop is covered now
        leaving?.invoke()
        val wm = service.getSystemService(WindowManager::class.java) ?: return
        // what the last one had on screen, if it was hidden only a few minutes ago (the open tab comes from OpenTab)
        val restore = savedState?.takeIf { restoreAge(android.os.SystemClock.elapsedRealtime() - savedAt) }
        val o = Owner(restore).also { owner = it }
        val ctx = NewTaskContext(service)
        org.oceanlive.nova.profile.Profiles.init(ctx)   // driver profiles, if the floating Nova started the process
        org.oceanlive.nova.ui.Themes.load(ctx)   // the chosen look, before the first frame
        val v = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            setContent {
                // no activity here: dialogs draw inline (ui/SafeDialogs.kt), a dialog window would be refused (BadTokenException)
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides o, LocalOnBackPressedDispatcherOwner provides o,
                    org.oceanlive.nova.ui.LocalDialogsAllowed provides false) {
                    NovaTheme { NovaApp() }
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,         // focusable: text fields work
            PixelFormat.OPAQUE,
        ).apply {
            // the keyboard shrinks the window, so the field being typed in stays above it (NovaApp pads by the insets)
            // ALWAYS_HIDDEN: the keyboard doesn't pop up by itself when the window gets focus (a field taking focus on
            // its own); a tap on a field still opens it.
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        }
        // Compose looks the owners up on the window's ROOT view (the frame), not on the ComposeView: without them here
        // it throws "ViewTreeLifecycleOwner not found from CarKeyFrame" and the whole service crashes (build 127).
        val f = CarKeyFrame(ctx, "drive overlay").apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            QuietKeyboard.hold(this)
            // no activity here to call the screens' BackHandlers
            onBack = { o.onBackPressedDispatcher.run { hasEnabledCallbacks().also { if (it) onBackPressed() } } }
            addView(v)
        }
        runCatching { wm.addView(f, lp) }.onSuccess {
            view = v
            frame = f
            coverOnceDrawn(v)
            org.oceanlive.nova.nav.LiveMap.hold(service, "overlay", true)   // the activity below is stopped: its hold is gone
            o.resume()
            raise()                                                  // floating buttons back on top
        }.onFailure { owner = null; DriveLog.lastOverlayError = it.javaClass.simpleName + ": " + it.message }
    }

    /** [showingFlow] turns true a moment after [v]'s first frame, or after [DRAWN_AT_MOST_MS] without one (screen off). */
    private fun coverOnceDrawn(v: View) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val covered = Runnable { if (view === v) showingState.value = true }
        main.postDelayed(covered, DRAWN_AT_MOST_MS)
        var drawn = false
        v.viewTreeObserver.addOnDrawListener {
            if (!drawn) { drawn = true; main.removeCallbacks(covered); main.postDelayed(covered, DRAWN_MS) }
        }
    }
    /** From the overlay's first drawing to its window being on the screen. */
    private const val DRAWN_MS = 200L
    private const val DRAWN_AT_MOST_MS = 2_000L

    /** Why the overlay is not up, for the Drive check. */
    fun whyNot(context: Context): String = when {
        view != null -> "it is up"
        !enabled(context) -> "\"Use Driftwood while driving\" is off"
        else -> DriveLog.lastOverlayError ?: "unknown"
    }

    /** A window on its way out, seen until what comes under it is ready ([hide]). */
    private var leaving: (() -> Unit)? = null
    private const val LEAVES_AT_MOST_MS = 3_000L

    /**
     * [until]: Driftwood's own screen builds itself anew under this one, which stays as a picture, without touch or focus, until that
     * says it is there: without it the driver saw a black screen, then an empty page (recorded in a car, 2026-12-30).
     */
    fun hide(context: Context, until: (() -> Boolean)? = null) {
        leaving?.invoke()
        val v = view ?: return
        org.oceanlive.nova.profile.Profiles.flushOnExit()
        SteeringAdjustRunner.cancelRecall()                       // the window hears no touch from here on: no Stop either
        val root: View = frame ?: v
        val wm = context.getSystemService(WindowManager::class.java)
        val still = until != null && (root.layoutParams as? WindowManager.LayoutParams)?.let { lp ->
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm?.updateViewLayout(root, lp) }.isSuccess } == true
        view = null
        frame = null
        showingState.value = false
        if (!still) org.oceanlive.nova.nav.LiveMap.hold(context, "overlay", false)
        // kept before the window goes: the composition's state is only there while it's attached
        // (a failed save keeps nothing: never an older overlay's state)
        owner?.let { o -> savedState = runCatching { o.save() }.getOrNull(); savedAt = android.os.SystemClock.elapsedRealtime() }
        val gone = owner; owner = null
        if (!still) { gone?.destroy(); runCatching { wm?.removeView(root) }; return }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val from = android.os.SystemClock.elapsedRealtime()
        lateinit var look: Runnable
        val end = {
            main.removeCallbacks(look); leaving = null
            if (view == null) org.oceanlive.nova.nav.LiveMap.hold(context, "overlay", false)
            gone?.destroy(); runCatching { wm?.removeView(root) }; Unit
        }
        look = Runnable { if (until!!() || android.os.SystemClock.elapsedRealtime() - from >= LEAVES_AT_MOST_MS) end() else main.postDelayed(look, 50) }
        leaving = end
        main.postDelayed(look, 50)
    }

    /** Activities started from inside the overlay need a new task (there is no activity under it). */
    private class NewTaskContext(base: Context) : ContextWrapper(base) {
        override fun startActivity(intent: Intent) = super.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        override fun startActivity(intent: Intent, options: Bundle?) = super.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
    }

    /** What Compose needs from an activity, for a window that has none. Pickers and permission prompts wait for Park. */
    private class Owner(restore: Bundle?) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner, ActivityResultRegistryOwner, OnBackPressedDispatcherOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this).also { it.performRestore(restore) }
        /** The state to give the next overlay (see [savedState]). */
        fun save(): Bundle = Bundle().also { saved.performSave(it) }
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        override val viewModelStore = ViewModelStore()
        override val onBackPressedDispatcher = OnBackPressedDispatcher()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, android.app.Activity.RESULT_CANCELED, null)   // not from a floating window
                needsActivity?.invoke()      // in Park: the real Nova comes up for it (tap again there)
            }
        }
        fun resume() { registry.currentState = Lifecycle.State.RESUMED }
        fun destroy() { registry.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
    }
}
