package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The no-video rule (docs/nova-app.md, "Driver display"): the driver display renders only Nova's own
 * Compose UI, Driftwood's own map and the still cover of the song. The only camera picture is the reverse camera's, and only in R.
 *
 * Checked at three levels:
 * - here, in the source: nothing on the driver display's code path can host media, video, web content,
 *   other apps' surfaces, presentations or casting, and only cluster/ReverseCamera.kt may touch a camera,
 *   a Surface or a TextureView;
 * - the gate (ReverseGateTest): the camera panel is shown only in R, hidden 1 s after;
 * - the composition (ClusterScreensTest): every driver-display picture records whether the camera's
 *   picture was composed, and only the reverse pictures compose it.
 */
class ClusterNoVideoTest {
    private val root = File("src/main/java/org/oceanlive/nova").let { if (it.exists()) it else File("app/src/main/java/org/oceanlive/nova") }

    /** Everything the driver display is built from. */
    private val clusterFiles: List<File> by lazy {
        val ui = File(root, "ui")
        (File(root, "cluster").listFiles().orEmpty().toList() +
            listOf("ClusterScreen.kt", "TelltaleIcons.kt", "ClusterBoard.kt", "ClusterThirds.kt", "ClusterLamps.kt", "ClusterMap.kt", "ClusterSong.kt", "ClusterInlay.kt").map { File(ui, it) } +
            File(root, "nav").listFiles().orEmpty().toList())
            .filter { it.isFile && it.name.endsWith(".kt") }
    }

    /** Code without comments (the rule is written out in comments, which mention the forbidden names). */
    private fun code(f: File): String = f.readText()
        .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("""//[^\n]*"""), "")

    /** Media, video, web, other apps' surfaces, mirroring, casting. Never on the driver display. */
    private val forbidden = listOf(
        "VideoView", "MediaPlayer", "ExoPlayer", "androidx.media3", "com.google.android.exoplayer", "PlayerView",
        "MediaCodec", "MediaController", "MediaSession", "WebView", "SurfaceView", "SurfaceControlViewHost",
        "Presentation", "MediaProjection", "VirtualDisplay", "createVirtualDisplay", "MediaRouter", "RemoteDisplay",
        "ActivityView", "TaskView", "ImageReader", "Bitmap", "AsyncImage", "painterResource", "Image(",
    )

    /** Camera and surface APIs: only in the reverse camera's own file. */
    private val cameraOnly = listOf("TextureView", "SurfaceTexture", "android.view.Surface", "camera2", "CameraManager", "AndroidView")

    @Test fun theFilesAreFound() {
        assertTrue("cluster sources at ${root.absolutePath}", clusterFiles.size >= 8)
        assertTrue(clusterFiles.any { it.name == "ReverseCamera.kt" })
        assertTrue(clusterFiles.any { it.name == "ClusterScreen.kt" })
    }

    @Test fun nothingOnTheDriverDisplayCanShowMediaOrVideo() {
        val hits = clusterFiles.flatMap { f -> forbidden.filter { it in code(f) }.map { "${f.name}: $it" } }
        assertEquals("forbidden on the driver display", emptyList<String>(), hits)
    }

    @Test fun onlyTheReverseCameraTouchesACameraOrSurface() {
        val hits = clusterFiles.filter { it.name != "ReverseCamera.kt" }
            .flatMap { f -> cameraOnly.filter { it in code(f) && !(f.name == "ClusterMap.kt" && it == "AndroidView") }.map { "${f.name}: $it" } }
        assertEquals("camera and surface code outside cluster/ReverseCamera.kt", emptyList<String>(), hits)
    }

    /** The one other view of its own is the map's: Driftwood's map and nothing else can be put there. */
    @Test fun theMapsPlaceTakesOnlyOurMap() {
        val map = code(File(root, "ui/ClusterMap.kt"))
        assertEquals(1, Regex("""AndroidView\(""").findAll(map).count())
        assertTrue("AndroidView({ map.view }, " in map)
        assertTrue("map is a NavMap", Regex("""val map = remember \{\s*try \{ NavMap\(""").containsMatchIn(map))
        assertEquals("the thirds take it from there", 0, Regex("""NavMap""").findAll(code(File(root, "ui/ClusterThirds.kt"))).count())
        // the song: its still cover through the media card's own picture, no player and no picture of another kind
        assertEquals(1, Regex("""StockCover\(n, """).findAll(code(File(root, "ui/ClusterSong.kt"))).count())
    }

    /** Nothing on the driver display runs by itself while driving: no endless animation, no blinking of our own. */
    @Test fun nothingMovesToDrawTheEye() {
        val hits = clusterFiles.filter { it.parentFile.name != "nav" }
            .flatMap { f -> listOf("InfiniteTransition", "infiniteRepeatable", "animateFloat", "Animatable(", "Crossfade", "AnimatedContent", "AnimatedVisibility").filter { it in code(f) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), hits)
    }

    @Test fun theCameraIsComposedInOnePlaceBehindTheGate() {
        val screen = code(File(root, "ui/ClusterScreen.kt"))
        // one call of the camera's picture, in the camera panel...
        assertEquals(1, Regex("""\.Feed\(""").findAll(screen).count())
        assertEquals(2, Regex("""CameraPanel\(camera,""").findAll(screen).count())
        // ...which is placed only when the reverse gate says so
        assertTrue(Regex("""if \(showCamera\) \{\s*ReverseSide\([^\n]*\n\s*CameraPanel\(camera""").containsMatchIn(screen))
        assertTrue("showCamera comes from the gate", "val showCamera = rememberReverseVisible(view.gear)" in screen)
        // no layout goes round it: the others are placed only while the gate says there is no reverse, or, on the flat display, given the panel
        assertEquals(2, Regex("""ClusterBoard\(view,""").findAll(screen).count())
        assertTrue(Regex("""if \(!showCamera && [^\n]*\) \{ ClusterBoard\(view, x, demo\); return@BoxWithConstraints \}""").containsMatchIn(screen))
        // one board in and out of reverse, so that speed and lights aren't built anew on the road: only its camera comes and goes
        assertTrue(Regex("""ClusterBoard\(view, x, demo, camera = if \(!showCamera\) null else \(\{\s*CompositionLocalProvider\([^\n]*\) \{ CameraPanel\(camera,""").containsMatchIn(screen))
        for (f in listOf("ClusterBoard.kt", "ClusterThirds.kt")) assertTrue(f, "Feed(" !in code(File(root, "ui/$f")) && "CameraPanel" !in code(File(root, "ui/$f")))
    }

    @Test fun theDriverDisplayLaunchesOnlyItsOwnActivity() {
        val display = code(File(root, "cluster/ClusterDisplay.kt"))
        val intents = Regex("""Intent\(context, (\w+)::class""").findAll(display).map { it.groupValues[1] }.toList()
        assertTrue(intents.isNotEmpty())
        assertTrue("launches only ClusterActivity: $intents", intents.all { it == "ClusterActivity" })
        val manifest = File(root, "../../../../AndroidManifest.xml").readText()
        val entry = Regex("""<activity\s+android:name="\.cluster\.ClusterActivity"[^>]*>""").find(manifest)!!.value
        assertTrue("ClusterActivity can't be started by other apps", "android:exported=\"false\"" in entry)
    }
}
