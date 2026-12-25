package org.oceanlive.nova.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.voice.VoiceIntent.OpenTab

class VoiceCommandsTest {
    private val apps = listOf("Spotify", "Waze", "YouTube Music", "ABRP", "Organic Maps", "Pocket Casts", "Chrome", "Netflix", "TuneIn Radio")

    private fun p(text: String) = VoiceCommands.parse(text, apps)
    private fun all(expected: VoiceIntent, vararg texts: String) {
        for (t in texts) assertEquals("\"$t\"", expected, p(t))
    }

    @Test fun opensTabs() {
        all(OpenTab(VoiceTab.HOME), "home", "go home", "open home", "go to home", "show the home screen", "hey nova go to the home screen please")
        all(OpenTab(VoiceTab.MEDIA), "open media", "media", "show me the media tab", "open music", "music", "open now playing", "um open the medium")
        all(OpenTab(VoiceTab.CAR), "open car", "show the car", "car screen", "open vehicle")
        all(OpenTab(VoiceTab.BATTERY), "battery", "open battery", "show me the battery", "go to battery", "open the battery page", "open batter")
        all(OpenTab(VoiceTab.BATTERY, "trips"), "open history", "show my trips", "trip history", "go to charging history", "show history")
        all(OpenTab(VoiceTab.CHARGE), "open charge", "open chargers", "chargers", "go to the charge tab", "charge", "show chargers")
        all(OpenTab(VoiceTab.CLIMATE), "open climate", "climate", "show climate control", "open climb it", "go to hvac")
        all(OpenTab(VoiceTab.APPS), "open apps", "apps", "show all apps", "open the app drawer", "my apps")
        all(OpenTab(VoiceTab.STORE), "open store", "open the app store", "store", "go to the store")
        all(OpenTab(VoiceTab.SETTINGS), "settings", "open settings", "go to settings", "open setting", "show preferences", "ok nova could you open the settings please", "open sittings", "open setings")
        all(OpenTab(VoiceTab.WATCH), "open watch", "open video")
    }

    @Test fun opensApps() {
        all(VoiceIntent.OpenApp("spotify", "Spotify"), "open spotify", "launch spotify", "spotify", "start spotify", "open the spotify app")
        assertEquals("Spotify", (p("open spot if i") as VoiceIntent.OpenApp).label)
        assertEquals("Waze", (p("open ways") as VoiceIntent.OpenApp).label)
        assertEquals("Waze", (p("launch waze") as VoiceIntent.OpenApp).label)
        assertEquals("Organic Maps", (p("open organic maps") as VoiceIntent.OpenApp).label)
        assertEquals("Organic Maps", (p("open maps") as VoiceIntent.OpenApp).label)
        assertEquals("YouTube Music", (p("open youtube music") as VoiceIntent.OpenApp).label)
        assertEquals("Pocket Casts", (p("open pocket casts") as VoiceIntent.OpenApp).label)
        assertEquals("Netflix", (p("can you open netflix") as VoiceIntent.OpenApp).label)
        assertEquals("ABRP", (p("open abrp") as VoiceIntent.OpenApp).label)
        assertEquals("TuneIn Radio", (p("open tunein radio") as VoiceIntent.OpenApp).label)
    }

    @Test fun unknownAppsStillAsk() {
        // no match: the executor says "I couldn't find an app called..."
        assertEquals(VoiceIntent.OpenApp("plex"), p("open plex"))
        // without the app list the parser keeps the words for the executor to match
        assertEquals(VoiceIntent.OpenApp("spotify"), VoiceCommands.parse("open spotify"))
        assertEquals(VoiceIntent.OpenApp("google maps"), VoiceCommands.parse("launch google maps"))
    }

    @Test fun playOnAnApp() {
        assertEquals("Spotify", (p("play spotify") as VoiceIntent.OpenApp).label)
        assertEquals("Spotify", (p("play music on spotify") as VoiceIntent.OpenApp).label)
        assertEquals(VoiceIntent.Media(MediaAction.PLAY), p("play jazz"))
    }

    @Test fun media() {
        all(VoiceIntent.Media(MediaAction.PLAY), "play", "resume", "play music", "keep playing", "continue", "unpause", "turn on the music",
            "start the music", "hey nova play some music", "play something", "play it", "please resume")
        all(VoiceIntent.Media(MediaAction.PAUSE), "pause", "stop", "stop the music", "pause the music", "paws", "pause music please",
            "turn off the music", "stop playing", "be quiet", "pose")
        all(VoiceIntent.Media(MediaAction.NEXT), "next", "skip", "next song", "next track", "skip this song", "skip it", "play the next song",
            "necks song", "skip this track", "change the song", "next station")
        all(VoiceIntent.Media(MediaAction.PREVIOUS), "previous", "previous song", "last song", "go back a song", "play the previous track",
            "back", "go back", "replay", "previous track please")
        all(VoiceIntent.Media(MediaAction.VOLUME_UP), "louder", "volume up", "turn it up", "turn up the volume", "turn the music up",
            "increase the volume", "make it louder", "lauder", "can you turn it up a bit", "too quiet", "turn the volume up please")
        all(VoiceIntent.Media(MediaAction.VOLUME_DOWN), "quieter", "volume down", "turn it down", "turn down the volume", "lower the volume",
            "too loud", "softer", "quite", "make it quieter", "turn the radio down")
    }

    @Test fun findChargers() {
        all(VoiceIntent.FindCharger(false), "find a charger", "find chargers", "nearest charger", "closest charger", "where can i charge",
            "find a charging station", "show me chargers nearby", "i need to charge", "any chargers around", "find a charter", "look for a charger")
        all(VoiceIntent.FindCharger(true), "find a fast charger", "nearest fast charger", "closest dc charger", "find a supercharger",
            "find a super charger", "where is the nearest fast charger", "find rapid chargers", "nearest d c fast charger", "fast charger")
    }

    @Test fun navigateToCharger() {
        all(VoiceIntent.NavigateToCharger(false), "navigate to the nearest charger", "take me to the nearest charger", "directions to a charger",
            "navigate to a charger", "drive to the closest charger", "take me to a charger", "route to the nearest charging station",
            "give me directions to the closest charger", "navigation to the nearest charger", "take me to the charger")
        all(VoiceIntent.NavigateToCharger(true), "navigate to the nearest fast charger", "take me to the nearest fast charger",
            "directions to a fast charger", "navigate to a supercharger", "take me to the closest dc charger", "navigate to nearest dc fast charger")
    }

    @Test fun navigateElsewhereIsNotOffered() {
        assertEquals(VoiceIntent.NavigateElsewhere("starbucks"), p("take me to starbucks"))
        assertTrue(p("navigate to chicago") is VoiceIntent.NavigateElsewhere)
    }

    /** Home, Work and the saved places: asked for by the car's own list, before anything is asked elsewhere. */
    @Test fun savedPlaces() {
        all(VoiceIntent.GoTo("Home"), "take me home", "drive me home", "navigate home", "navigate to my house", "bring me home please", "directions home", "take me to my house")
        all(VoiceIntent.GoTo("Work"), "go to work", "take me to work", "navigate to work", "drive to the office", "hey nova take me to work")
        val saved = listOf("Gym", "Mom's place", "12 Elm Street", "Home", "Media Lab")
        fun q(t: String) = VoiceCommands.parse(t, apps, saved)
        for ((t, name) in listOf("take me to the gym" to "Gym", "go to the gym" to "Gym", "navigate to moms place" to "Mom's place", "drive to mom's place" to "Mom's place", "navigate to 12 elm street" to "12 Elm Street",
                "take me to 12 elm streets" to "12 Elm Street", "go to media lab" to "Media Lab", "take me home" to "Home")) assertEquals(t, VoiceIntent.GoTo(name), q(t))
        // a page, an app, a charger and a place nobody saved stay what they are
        assertEquals(OpenTab(VoiceTab.MEDIA), q("go to media")); assertEquals("Spotify", (q("go to spotify") as VoiceIntent.OpenApp).label)
        assertEquals(VoiceIntent.NavigateToCharger(false), q("take me to the nearest charger")); assertEquals(VoiceIntent.NavigateElsewhere("starbucks"), q("take me to starbucks"))
        assertEquals("the Home page, as ever", OpenTab(VoiceTab.HOME), q("go home"))
        // done on the car: never a question for the copilot
        assertTrue(Dictation.isCommand(q("take me to the gym"))); assertFalse(Dictation.isCommand(q("take me to starbucks")))
    }

    @Test fun statusQuestions() {
        all(VoiceIntent.Status(StatusKind.BATTERY), "what's my battery", "what is my battery", "what's my charge", "how much battery do i have",
            "battery level", "what's the battery at", "how much charge is left", "what's my state of charge", "how's the battery",
            "battery percentage", "what percent am i at", "how full is the battery", "am i charging", "what is my batter level",
            "tell me the battery level", "check the battery")
        all(VoiceIntent.Status(StatusKind.RANGE), "how much range", "what's my range", "how far can i go", "how many miles left",
            "range", "how much range do i have", "how much rain do i have", "how many kilometers left", "what's my rain",
            "how far can i drive", "miles to empty", "how many km left")
        all(VoiceIntent.Status(StatusKind.BATTERY_12V), "how's my 12 volt battery", "how is my twelve volt battery", "12v battery",
            "what's the 12 volt", "check the twelve volt battery", "how is the small battery", "how's my 12-volt battery", "twelve vault battery")
        all(VoiceIntent.Status(StatusKind.OUTSIDE_TEMP), "what's the outside temperature", "what is the temperature outside", "how cold is it",
            "how hot is it outside", "outside temperature", "what's the weather", "temperature", "how cold is it outside", "is it freezing outside",
            "what is the temp outside")
    }

    /** The climate is done by voice (ClimateWordsTest), the rest of the car isn't. */
    @Test fun carControlsAreDeclined() {
        for (t in listOf("lock the car", "unlock the doors", "open the trunk", "open the frunk", "roll down the windows",
                "switch to hyper mode", "honk the horn", "precondition the cabin", "turn on the lights", "open the sunroof"))
            assertTrue("\"$t\" -> ${p(t)}", p(t) is VoiceIntent.CarControl)
    }

    @Test fun novaNavigation() {
        all(VoiceIntent.Navigation(NavAction.STOP), "stop navigation", "hey nova end navigation", "cancel the route", "end the trip")
        all(VoiceIntent.Navigation(NavAction.MUTE), "mute navigation", "mute the directions")
        all(VoiceIntent.Navigation(NavAction.UNMUTE), "unmute navigation", "unmute directions")
        // plain "mute" is the car's speakers, plain "cancel" still closes the panel
        assertEquals(VoiceIntent.Media(MediaAction.MUTE), p("mute"))
        assertEquals(VoiceIntent.Cancel, p("cancel"))
    }

    @Test fun helpAndCancel() {
        all(VoiceIntent.Help, "what can i say", "what can you do", "hey nova what can i say", "what are my options", "voice commands")
        // "help" opens the Help screen (the guide); "what can I say" keeps the list of commands
        all(OpenTab(VoiceTab.SETTINGS, "help"), "help", "open help", "help me", "show help", "hey nova help", "open the user guide",
            "show me the guide", "open the help screen", "go to the user guide", "open the manual")
        assertEquals("Help", VoiceCommands.tabName(OpenTab(VoiceTab.SETTINGS, "help")))
        all(VoiceIntent.Cancel, "cancel", "never mind", "nevermind", "forget it", "no", "cancel that", "stop listening", "nothing", "never mind thanks")
    }

    @Test fun unknownInput() {
        assertEquals(VoiceIntent.Unknown(""), p(""))
        assertEquals(VoiceIntent.Unknown(""), p("   "))
        assertEquals(VoiceIntent.Unknown(""), p("[unk]"))
        assertEquals(VoiceIntent.Unknown(""), p("hey nova"))
        assertEquals(VoiceIntent.Unknown(""), p("um uh"))
        assertTrue(p("the quick brown fox") is VoiceIntent.Unknown)
        assertTrue(p("banana") is VoiceIntent.Unknown)
        assertTrue(p("[unk] [unk]") is VoiceIntent.Unknown)
        assertTrue(p("why is the sky blue") is VoiceIntent.Unknown)
    }

    @Test fun unkTokensAndPunctuationAreIgnored() {
        assertEquals(VoiceIntent.Media(MediaAction.PAUSE), p("[unk] pause [unk]"))
        assertEquals(OpenTab(VoiceTab.SETTINGS), p("Open Settings!"))
        assertEquals(VoiceIntent.Status(StatusKind.RANGE), p("What’s my range?"))
    }

    @Test fun cleaning() {
        assertEquals("open settings", VoiceCommands.clean("Hey Nova, could you please open settings for me"))
        assertEquals("what is my battery", VoiceCommands.clean("um what's my battery"))
        assertEquals("twelve volt battery", VoiceCommands.clean("12V battery"))
        assertEquals("pause", VoiceCommands.clean("paws"))
    }

    @Test fun matchApp() {
        assertEquals("Spotify", VoiceCommands.matchApp("spotify", apps))
        assertEquals("Spotify", VoiceCommands.matchApp("spotty fi", apps))
        assertEquals("Waze", VoiceCommands.matchApp("ways", apps))
        assertEquals("YouTube Music", VoiceCommands.matchApp("youtube", apps))
        assertNull(VoiceCommands.matchApp("calculator", apps))
        assertNull(VoiceCommands.matchApp("a", apps))
        assertNull(VoiceCommands.matchApp("spotify", emptyList()))
        // names the speech model doesn't know are said with words it does
        assertEquals("ABRP", VoiceCommands.matchApp("a better route planner", apps))
        assertEquals("Deezer", VoiceCommands.matchApp("teaser", apps + "Deezer"))
        assertEquals("PlugShare", VoiceCommands.matchApp("plug share", apps + "PlugShare"))
        assertEquals("ABRP", (p("open route planner") as VoiceIntent.OpenApp).label)
    }

    @Test fun sound() {
        assertEquals(VoiceCommands.sound("waze"), VoiceCommands.sound("ways"))
        assertEquals(VoiceCommands.sound("spotify"), VoiceCommands.sound("spotifi"))
        assertTrue(VoiceCommands.sound("netflix") != VoiceCommands.sound("spotify"))
    }

    @Test fun vocabularyCoversTheCommands() {
        val v = VoiceCommands.vocabulary(listOf("Spotify", "Organic Maps", "YouTube Music!"))
        for (ph in listOf("open settings", "pause", "next song", "louder", "find a fast charger", "navigate to the nearest charger",
                "how much range", "what can i say", "cancel", "open spotify", "organic maps", "open youtube music", "how's my twelve volt battery"))
            assertTrue(ph, ph in v)
        assertEquals(v.size, v.distinct().size)
        val w = VoiceCommands.vocabulary(listOf("Waze", "PlugShare", "CoastPlay"))
        for (ph in listOf("open ways", "plug share", "open coast play")) assertTrue(ph, ph in w)
        // lower case, model-lexicon spelling only (no digits needed, no symbols)
        assertTrue(v.all { it == it.lowercase() && Regex("[a-z0-9' ]+").matches(it) })
        // every phrase in the vocabulary parses to something (the grammar never offers words the parser can't use)
        val known = VoiceCommands.vocabulary()
        val fillers = setOf("hey nova", "nova", "please", "can you", "could you", "i want to", "the", "my", "a", "to", "on") + ClimateWords.STEMS + ClimateWords.NUMBERS
        for (ph in known - fillers) assertTrue("\"$ph\" -> ${VoiceCommands.parse(ph)}", VoiceCommands.parse(ph) !is VoiceIntent.Unknown)
    }

    @Test fun routeTab() {
        assertEquals(VoiceIntent.OpenTab(VoiceTab.ROUTE), p("open the trip planner"))
        assertEquals(VoiceIntent.OpenTab(VoiceTab.ROUTE), p("planner"))
        assertEquals("ABRP", (p("open route planner") as VoiceIntent.OpenApp).label)
    }

    @Test fun voiceTabsMatchNovasTabs() {
        // VoiceActions maps with Tab.valueOf(name): the names must stay the same as ui/MainActivity.kt's enum Tab
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui/MainActivity.kt").readText()
        val body = Regex("enum class Tab\\([^)]*\\)\\s*\\{(.*?)\\}", RegexOption.DOT_MATCHES_ALL).find(src)!!.groupValues[1]
        val names = Regex("\\b([A-Z_]+)\\(\"").findAll(body).map { it.groupValues[1] }.toSet()
        // nothing about phone calls goes by voice (phone/Calls.kt)
        assertEquals(names - "PHONE", VoiceTab.entries.map { it.name }.toSet())
    }

    @Test fun neverThrowsOnOddInput() {
        val odd = listOf("!!!", "123", "open", "play the", "navigate", "find", "what", "how", "'", "\u2019s", "open open open", "a".repeat(500),
            "take me to", "turn", "set", "what is", "on", "the the the", "nova nova nova", "\n\t", "ok", "play on", "listen on spotify")
        for (t in odd) p(t)
        assertEquals(VoiceIntent.Unknown("open"), p("open"))
    }

    @Test fun tabNames() {
        assertEquals("History", VoiceCommands.tabName(OpenTab(VoiceTab.BATTERY, "trips")))
        assertEquals("Charge", VoiceCommands.tabName(OpenTab(VoiceTab.CHARGE)))
    }

    @Test fun carPlayAndAndroidAutoOpenCoastPlay() {
        val labels = listOf("CoastPlay", "Spotify", "Waze")
        for (q in listOf("carplay", "car play", "android auto", "coast play")) assertEquals(q, "CoastPlay", VoiceCommands.matchApp(q, labels))
        // a real app with that name still wins over the alias
        assertEquals("Android Auto", VoiceCommands.matchApp("android auto", listOf("CoastPlay", "Android Auto")))
    }

    @Test fun navigationTabChargingNeedsAndWarmth() {
        for (q in listOf("open navigation", "open the map", "show the map")) assertEquals(q, OpenTab(VoiceTab.NAVIGATE), p(q))
        for (q in listOf("i need to charge", "where can i charge", "is there a place to charge"))
            assertTrue("$q -> ${p(q)}", p(q) is VoiceIntent.FindCharger)
        // asked about the car, not about a place
        for (q in listOf("do i need to charge", "when do i need to charge", "do i need a charge", "how long until i need to charge"))
            assertEquals(q, VoiceIntent.Status(StatusKind.BATTERY), p(q))
        // the cabin's temperature isn't the one outside
        for (q in listOf("how hot is it in here", "what is the temperature in the car", "how cold is it inside"))
            assertTrue("$q -> ${p(q)}", p(q) != VoiceIntent.Status(StatusKind.OUTSIDE_TEMP))
        assertEquals(VoiceIntent.Status(StatusKind.OUTSIDE_TEMP), p("is it quite cold outside"))
        assertEquals(VoiceIntent.Media(MediaAction.VOLUME_DOWN), p("quite"))      // a misheard "quiet", alone
    }
}
