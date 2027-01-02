package org.oceanlive.nova.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.oceanlive.nova.media.PrimeVideo
import org.oceanlive.nova.message.MessageIcon
import org.oceanlive.nova.message.Messages

/**
 * Prime Video, full screen, like the app: Amazon's own website (primevideo.com) in the car's System WebView with no
 * address bar, no menus and no Driftwood chrome while watching. Driftwood's floating Back works as everywhere (back in
 * the site, then closes). Why a WebView and what its limits are: media/PrimeVideo.kt.
 *
 * - Sign-in stays: cookies are kept (and flushed when the player leaves the screen), third-party cookies on for
 *   Amazon's sign-in pages.
 * - Widevine: RESOURCE_PROTECTED_MEDIA_ID is granted only to Amazon's own https pages (PrimeVideo.mayGrantProtectedMedia),
 *   the car's MediaDrm does the rest. Nothing about Amazon's DRM is changed or worked around.
 * - Only Amazon's pages are shown as the page (PrimeVideo.navigation checks every top-level navigation); other links
 *   open in Firefox, app links are dropped. Frames inside an Amazon page (Amazon's sign-in checks, and whatever
 *   third-party frames Amazon itself embeds) load as Amazon's page asks: they are not host-checked, since blocking them
 *   could break sign-in or playback and can't be tested off the car. Widevine stays Amazon-only either way
 *   (onPermissionRequest checks the requesting origin).
 * - Full-screen video (the site's full-screen button) fills the screen through onShowCustomView. The car's screen is
 *   portrait and fixed, so a film plays letterboxed across its width: turning the picture sideways would need the
 *   screen itself turned.
 * - Park only: opens only in Park (PrimeLaunch.open), and when the car leaves Park (PrimeVideo.gate) the film is
 *   paused, the picture hidden and a "plays in Park" card shown until P is read again. While hidden the page can't
 *   start anything again: autoplay needs a tap again, the WebView's media is paused (WebView.onPause), and anything
 *   that still reports playing is paused on every 2 s check, with no audio focus and no keep-screen-on. The car's own
 *   driving lock covers this screen too; this is Driftwood's own guard on top.
 * - Keeps the screen on and holds audio focus only while something plays; gives way to calls, voice and the
 *   car's announcements (paused on a loss, resumed after a short one).
 * - Light on the Atom: hardware-accelerated window (no extra layer on the WebView, which would cost a copy per frame),
 *   no zoom, no scrollbars or overscroll glow, no geolocation, file or content access, no pre-rendering off screen.
 */
class PrimeVideoActivity : Activity() {
    /** Back to Driftwood, not to what Android has under this page. */
    override fun finish() { org.oceanlive.nova.ui.BackToDriftwood.from(this); super.finish() }

    override fun attachBaseContext(newBase: android.content.Context) {
        Lang.load(newBase)
        super.attachBaseContext(Lang.wrap(newBase))
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var splash: TextView
    private lateinit var cover: LinearLayout
    private lateinit var coverText: TextView
    private lateinit var coverButtons: LinearLayout
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var gate = PrimeVideo.Gate(false)
    private var started = false
    private var playing = false
    private var scriptErrors = 0
    private var offered = false
    private var failed = false
    /** The cover on screen is the "couldn't reach" one (cleared by the next good page load). */
    private var errorCover = false
    private var resumed = false
    /** The "play it in Firefox?" question is open: it comes back after the Park cover went over it. */
    private var offerOpen = false
    /** The page's process ended (out of memory, a crash): the view can't be used any more. */
    private var dead = false
    private val alive get() = ::web.isInitialized && !dead

    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var focus: AudioFocusRequest? = null
    /** Paused for a short audio-focus loss (a call, voice, a navigation prompt): plays again when focus comes back. */
    private var pausedForFocus = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        immersive()
        WebView.setWebContentsDebuggingEnabled(false)
        // no WebView on the car, or it is being replaced right now: making one throws
        web = runCatching { WebView(this) }.getOrElse {
            toast("This screen has no web engine to play Prime Video with")
            finish(); return
        }
        web.apply {
            setBackgroundColor(Color.BLACK)
            isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // the film's renderer keeps its priority while on screen, and gives it up when the player is away
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        }
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION") databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false          // autoplay: trailers and the next episode
            userAgentString = PrimeVideo.USER_AGENT
            useWideViewPort = true; loadWithOverviewMode = true
            setSupportZoom(false); builtInZoomControls = false; displayZoomControls = false
            textZoom = 100
            allowFileAccess = false; allowContentAccess = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)                  // "open in a new window" opens here (and passes the host check)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            offscreenPreRaster = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
        web.webViewClient = Client()
        web.webChromeClient = Chrome()

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; isIndeterminate = false
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        splash = TextView(this).apply {
            text = org.oceanlive.nova.ui.Lang.t("Prime Video"); setTextColor(Color.WHITE); textSize = 34f; gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setBackgroundColor(Color.BLACK)
        }
        coverText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 22f; gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }
        coverButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, 36, 0, 0) }
        cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(64, 64, 64, 64)
            setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = true
            addView(coverText); addView(coverButtons)
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(web, FrameLayout.LayoutParams(-1, -1))
            addView(splash, FrameLayout.LayoutParams(-1, -1))
            addView(progress, FrameLayout.LayoutParams(-1, 8, Gravity.TOP))
            addView(cover, FrameLayout.LayoutParams(-1, -1))
        }
        setContentView(root)

        gate = PrimeVideo.startGate(org.oceanlive.nova.Hub.state.value.vehicle)
        applyGate()
        web.loadUrl(savedInstanceState?.getString(PAGE)?.takeIf { PrimeVideo.navigation(it) == PrimeVideo.Nav.LOAD } ?: PrimeVideo.HOME)
    }

    // only the page's address: the WebView's own saved state holds its whole history and can be too big for Android to
    // keep (a crash when the screen goes away)
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        if (alive) web.url?.takeIf { it.length < 2_000 }?.let { out.putString(PAGE, it) }
    }

    private fun immersive() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) immersive() }

    // ---- Park ----

    /** Reads the gear every half second while the player is on screen, also under a window over it (PrimeVideo.gate). */
    private val watchGear = object : Runnable {
        override fun run() {
            if (!alive) return
            val v = org.oceanlive.nova.Hub.state.value.vehicle
            val next = PrimeVideo.gate(gate, v, android.os.SystemClock.elapsedRealtime())
            val changed = next.showing != gate.showing
            gate = next
            if (changed) applyGate()
            main.postDelayed(this, 500)
        }
    }

    private fun applyGate() {
        if (gate.showing) {
            web.settings.mediaPlaybackRequiresUserGesture = false  // autoplay again (trailers, the next episode)
            if (resumed) web.onResume()
            web.visibility = View.VISIBLE
            if (failed) showErrorCover()
            else if (offerOpen) offerFirefox()
            else hideCover()
        } else {
            pauseMedia()
            hideFullScreen()
            // nothing may start again behind the cover: no autoplay, this WebView's media paused (not pauseTimers,
            // which would freeze Driftwood's other WebViews), no focus or screen-on
            web.settings.mediaPlaybackRequiresUserGesture = true
            web.onPause()
            pausedForFocus = false; setPlaying(false); dropFocus()
            web.visibility = View.INVISIBLE
            showCover("Prime Video plays in Park.\n\nIt's paused and comes back when you're in Park.", "Close" to { finish() })
        }
    }

    private fun showErrorCover() {
        showCover("Couldn't reach Prime Video.\nCheck the car's connection.", "Try again" to { failed = false; hideCover(); web.reload() })
        errorCover = true
    }

    // ---- the page ----

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            if (!req.isForMainFrame) return false             // frames inside Amazon's page load as it asks (see the class doc)
            val url = req.url.toString()
            return when (PrimeVideo.navigation(url)) {
                PrimeVideo.Nav.LOAD -> false
                PrimeVideo.Nav.UPGRADE -> { view.loadUrl(PrimeVideo.https(url)); true }
                PrimeVideo.Nav.ELSEWHERE -> {
                    if (!PrimeLaunch.openElsewhere(this@PrimeVideoActivity, url)) toast("Prime Video opens only Amazon's own pages")
                    true
                }
                PrimeVideo.Nav.BLOCK -> true                    // intent:// to Amazon's app, market:, mailto: ...
            }
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            // a form that posts to another site never asks shouldOverrideUrlLoading: the same check here
            if (!url.isNullOrEmpty() && url != "about:blank" && PrimeVideo.navigation(url) != PrimeVideo.Nav.LOAD) {
                view.stopLoading()
                when (PrimeVideo.navigation(url)) {
                    PrimeVideo.Nav.UPGRADE -> view.loadUrl(PrimeVideo.https(url))
                    PrimeVideo.Nav.ELSEWHERE -> {
                        if (!PrimeLaunch.openElsewhere(this@PrimeVideoActivity, url)) toast("Prime Video opens only Amazon's own pages")
                        view.loadUrl(PrimeVideo.HOME)
                    }
                    else -> view.loadUrl(PrimeVideo.HOME)
                }
                return
            }
            scriptErrors = 0
            failed = false                                    // a new page: an earlier failure no longer stands
            progress.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView, url: String?) {
            progress.visibility = View.GONE
            if (!failed && errorCover) hideCover()            // loaded fine (Back, a link): the error card goes
            if (!started) { started = true; splash.animate().alpha(0f).setDuration(250).withEndAction { splash.visibility = View.GONE } }
            flushCookies()
            // a few seconds on, ask what the page shows: "browser not supported", or a blank page whose scripts failed
            if (!offered && PrimeLaunch.engine(this@PrimeVideoActivity) == PrimeVideo.Engine.DRIFTWOOD) main.postDelayed(checkPage, 4_000)
        }

        override fun onReceivedError(view: WebView, req: WebResourceRequest, error: WebResourceError) {
            if (!req.isForMainFrame) return
            failed = true
            progress.visibility = View.GONE
            splash.visibility = View.GONE
            if (gate.showing) applyGate()
        }

        // without this Android ends all of Driftwood, the car's home screen, with the page's process
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (dead) return true
            hideFullScreen()
            dead = true
            main.removeCallbacksAndMessages(null)
            playing = false; pausedForFocus = false; dropFocus()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            root.removeView(view)
            view.destroy()
            toast("Prime Video stopped. Open it again.")
            finish()
            return true
        }
    }

    private val checkPage = Runnable {
        if (isFinishing || offered || !alive) return@Runnable
        web.evaluateJavascript(JS_TEXT) { raw ->
            val text = runCatching { org.json.JSONArray("[$raw]").optString(0, "") }.getOrDefault("")
            if (PrimeVideo.classify(text, scriptErrors) != PrimeVideo.Page.OK && gate.showing) offerFirefox()
        }
    }

    /** Amazon says this browser isn't supported (or its page didn't run): offer the other engine, once. */
    private fun offerFirefox() {
        offered = true; offerOpen = true
        val fx = PrimeLaunch.firefox(this)
        showCover("Prime Video doesn't run in this car's built-in browser (Chromium ${PrimeLaunch.webViewMajor() ?: "?"}).\n\n" +
            if (fx != null) "Play it in Firefox instead? You can switch back on the Watch tab." else "Install Firefox from Driftwood's Store to play it there.",
            *listOfNotNull(
                fx?.let { "Use Firefox" to {
                    PrimeLaunch.setEngine(this, PrimeVideo.Engine.FIREFOX)
                    PrimeLaunch.openFirefox(this, it)?.let(::toast)
                    finish()
                } },
                "Keep this" to { offerOpen = false; hideCover() },
            ).toTypedArray())
    }

    private inner class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            val want = request.resources.contains(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
            if (want && PrimeVideo.mayGrantProtectedMedia(request.origin?.toString()))
                request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
            else request.deny()                               // camera, microphone, and anyone else's DRM
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)

        override fun onProgressChanged(view: WebView, newProgress: Int) { progress.progress = newProgress }

        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR && m.message()?.contains("SyntaxError") == true) scriptErrors++
            return true                                       // nothing of the site's console in Driftwood's log
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (!gate.showing) { callback.onCustomViewHidden(); return }
            hideFullScreen()
            fullView = view; fullCallback = callback
            view.setBackgroundColor(Color.BLACK)
            root.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            web.visibility = View.INVISIBLE
            immersive()
        }

        override fun onHideCustomView() = hideFullScreen()

        // black, not Chromium's grey play-button poster, before a video's first frame
        override fun getDefaultVideoPoster(): android.graphics.Bitmap =
            android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
    }

    private fun hideFullScreen() {
        val v = fullView ?: return
        fullView = null
        root.removeView(v)
        fullCallback?.let { runCatching { it.onCustomViewHidden() } }; fullCallback = null
        if (gate.showing) web.visibility = View.VISIBLE
    }

    // ---- playing: screen on, audio focus ----

    /** Every 2 s: whether a video plays, for the screen and audio focus (no script interface exposed to the site). */
    private val watchPlaying = object : Runnable {
        override fun run() {
            if (!alive) return
            web.evaluateJavascript(JS_PLAYING) { r ->
                if (!resumed || !alive) return@evaluateJavascript     // the answer came after the player left the screen
                val on = r?.trim() == "1"
                if (on && !gate.showing) pauseMedia()         // started behind the Park cover: stop it again
                setPlaying(on && gate.showing)
            }
            main.postDelayed(this, 2_000)
        }
    }

    private fun setPlaying(now: Boolean) {
        if (now && !gate.showing) return                  // never keep the screen on or take audio outside Park
        if (now == playing) return
        playing = now
        if (now) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            pausedForFocus = false
            // refused (a call): the film waits rather than talking over it
            if (!takeFocus()) {
                pauseMedia()
                playing = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (!pausedForFocus) dropFocus()                  // still waiting to resume after a short loss
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { pausedForFocus = false; pauseMedia(); setPlaying(false); dropFocus() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { if (playing) { pausedForFocus = true; pauseMedia() } }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedForFocus) {
                pausedForFocus = false
                if (gate.showing && alive) web.evaluateJavascript(JS_RESUME, null)
                else dropFocus()                              // not resuming (left Park meanwhile): give the car its audio back
            }
            // LOSS_TRANSIENT_CAN_DUCK: Android lowers the film by itself (willPauseWhenDucked false)
        }
    }

    /** Whether the player has the car's audio (asked for if it didn't). */
    private fun takeFocus(): Boolean {
        if (focus != null) return true
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener, main)
            .build()
        if (audio.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = req
        return focus != null
    }

    private fun dropFocus() { focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null }

    private fun pauseMedia() { if (alive) web.evaluateJavascript(JS_PAUSE, null) }

    // ---- covers ----

    private fun showCover(text: String, vararg buttons: Pair<String, () -> Unit>) {
        errorCover = false
        coverText.text = Lang.t(text)
        coverButtons.removeAllViews()
        buttons.forEachIndexed { i, (label, act) ->
            coverButtons.addView(Button(this).apply {
                this.text = Lang.t(label); isAllCaps = false; textSize = 20f
                setTextColor(if (i == 0) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply { cornerRadius = 60f; setColor(if (i == 0) ACCENT else 0x33FFFFFF) }
                setPadding(48, 20, 48, 20)
                setOnClickListener { act() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(16, 0, 16, 0) })
        }
        cover.visibility = View.VISIBLE
    }

    private fun hideCover() { cover.visibility = View.GONE; errorCover = false }

    private fun toast(s: String) = Messages.show(this, s, MessageIcon.VIDEO)

    // ---- lifecycle ----

    override fun onStart() {
        super.onStart()
        if (alive) main.post(watchGear)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!alive) return
        if (gate.showing) web.onResume()
        immersive()
        main.postDelayed(watchPlaying, 2_000)
    }

    override fun onPause() {
        resumed = false
        main.removeCallbacks(watchPlaying)
        if (alive) flushCookies()
        super.onPause()
    }

    override fun onStop() {
        // covered (the car's driving lock, Fisker's screen, another app) or closed: the film stops with the picture.
        // Not WebView.pauseTimers(): that would freeze every WebView in Driftwood's process.
        main.removeCallbacks(watchGear)
        pauseMedia(); pausedForFocus = false; setPlaying(false); dropFocus()
        if (alive) web.onPause()
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        dropFocus()
        if (alive) { (web.parent as? ViewGroup)?.removeView(web); web.destroy() }
        super.onDestroy()
    }

    @Deprecated("Back: out of full screen, then back in the site, then close")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            !alive -> super.onBackPressed()
            fullView != null -> hideFullScreen()
            cover.visibility == View.VISIBLE && gate.showing && !failed -> { offerOpen = false; hideCover() }
            web.canGoBack() && gate.showing -> web.goBack()
            else -> super.onBackPressed()
        }
    }

    companion object {
        private const val PAGE = "page"
        private val cookies by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "prime-cookies").apply { isDaemon = true } } }
        /** Writes the sign-in to disk now, off the main thread (it waits for the disk). */
        private fun flushCookies() = cookies.execute { runCatching { CookieManager.getInstance().flush() } }
        private const val ACCENT = 0xFF3AA8FF.toInt()
        // plain ES5: this WebView is Chromium 61
        private const val JS_PAUSE = "(function(){var a=document.querySelectorAll('video,audio');for(var i=0;i<a.length;i++){try{a[i].pause()}catch(e){}}})()"
        private const val JS_RESUME = "(function(){var v=document.querySelector('video');if(v&&v.paused){var p=v.play();if(p&&p.catch)p.catch(function(){})}})()"
        private const val JS_PLAYING = "(function(){var a=document.querySelectorAll('video,audio');for(var i=0;i<a.length;i++){var m=a[i];if(!m.paused&&!m.ended&&m.readyState>2)return 1}return 0})()"
        private const val JS_TEXT = "(function(){return document.body?String(document.body.innerText||'').slice(0,6000):''})()"
    }
}
